"""Job matching: suggestions, automatic exact matches, manual choices that survive a re-parse, splits, credits,
and the HTTP endpoints. Synthetic data only."""
import json
import os
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import bokforing  # noqa: E402
import matching  # noqa: E402
JOBS = [
    {"id": "j1", "number": 1001, "customerId": "c1", "title": "Kitchen", "finished": 0, "deleted": 0},
    {"id": "j2", "number": 1002, "customerId": "c2", "title": "Garage", "finished": 0, "deleted": 0},
    {"id": "j3", "number": 1003, "customerId": "c2", "title": "Old garage job", "finished": 1, "deleted": 0},
]
CUSTOMERS = [{"id": "c1", "name": "Testkyl AB", "finished": 0, "deleted": 0},
             {"id": "c2", "name": "Exempelvägens Glas", "finished": 0, "deleted": 0}]


def build(db):
    """Three mirrored invoices: exact job number, customer name only, and a credit with no reference."""
    def inv(i, number, date, supplier="Ahlsell", typ="invoice"):
        db.execute("INSERT INTO ext_invoices (ext_id, supplier, document_type, invoice_number, invoice_date, first_seen, "
                   "last_seen, updated_at, parse_status, parse_supplier, parse_warnings, net_ore, lines_net_ore) "
                   "VALUES (?,?,?,?,?,1,1,1,'ok',?, '[]', 0, 0)", (i, supplier, typ, number, date, supplier))

    def order(i, idx, no, refs, cands):
        db.execute("INSERT INTO ext_orders (ext_id, idx, order_no, refs, job_candidates, order_net_ore) VALUES (?,?,?,?,?,NULL)",
                   (i, idx, no, json.dumps(refs), json.dumps(cands)))

    def line(i, idx, n, art, qty, net):
        db.execute("INSERT INTO ext_lines (ext_id, order_idx, line_no, article, description, qty, net_ore, kind) "
                   "VALUES (?,?,?,?,?,?,?,'item')", (i, idx, n, art, "Test " + art, qty, net))

    inv(1, "A1", "2026-02-01")
    order(1, 1, "o1", [{"field": "Godsmärke", "value": "1002"}], [{"job": 1002, "kind": "exact", "field": "Godsmärke"}])
    line(1, 1, 1, "X1", "1", 10000)
    line(1, 1, 2, "X2", "2", 5000)
    inv(2, "B2", "2026-02-02", "Elektroskandia")
    order(2, 1, "o2", [{"field": "Beställarens referens", "value": "Exempelvagens glas"}], [])
    line(2, 1, 1, "Y1", "1", 20000)
    line(2, 1, 2, "Y1", "1", 20000)  # same article twice: two separate lines
    inv(3, "C3", "2026-02-03", "Elektroskandia", "credit")
    order(3, 1, "o3", [], [])
    line(3, 1, 1, "Z1", "1", -3000)
    db.commit()


def unit():
    # name matching: whole words, accents and case folded, never on short or generic text
    assert matching.name_matches("Exempelvagens glas", "Exempelvägens Glas")
    assert matching.name_matches("TESTKYL", "Testkyl Kyl")
    assert not matching.name_matches("AB", "Testkyl AB")
    assert not matching.name_matches("Kyl", "Testkyl AB")

    auto, sugg, notes = matching.suggestions_for([], [{"job": 1002, "kind": "exact", "field": "f"}], JOBS, CUSTOMERS)
    assert auto == "j2" and sugg[0]["kind"] == "exact"
    auto, sugg, notes = matching.suggestions_for([], [{"job": 1002, "kind": "embedded", "field": "f"}], JOBS, CUSTOMERS)
    assert auto is None and sugg[0]["kind"] == "embedded"  # a number inside text is only a suggestion
    auto, sugg, notes = matching.suggestions_for([], [{"job": 4242, "kind": "exact", "field": "f"}], JOBS, CUSTOMERS)
    assert auto is None and notes and not sugg  # a number that is no job is never guessed
    auto, sugg, notes = matching.suggestions_for([{"field": "r", "value": "Exempelvagens glas"}], [], JOBS, CUSTOMERS)
    assert auto is None and [s["jobNo"] for s in sugg] == [1002, 1003] and {s["kind"] for s in sugg} == {"name"}

    db = bokforing.open_db(":memory:")
    matching.open_db(db)
    build(db)

    out = matching.list_invoices(db, JOBS, CUSTOMERS, state="all")
    by = {v["extId"]: v for v in out["items"]}
    assert by[1]["state"] == "matched" and all(l["method"] == "auto" for l in by[1]["orders"][0]["lines"])
    assert by[2]["state"] == "suggested" and by[3]["state"] == "unmatched"
    assert out["counts"]["matched"] == 1 and out["counts"]["suggested"] == 1 and out["counts"]["unmatched"] == 1
    assert [v["extId"] for v in matching.list_invoices(db, JOBS, CUSTOMERS, state="open")["items"]] == [3, 2]

    # the whole order to a job in one go; the two identical lines get different keys
    keys = [l["key"] for l in by[2]["orders"][0]["lines"]]
    assert len(set(keys)) == 2
    matching.assign(db, JOBS, 2, order_idx=1, job_id="j3")
    v = matching.list_invoices(db, JOBS, CUSTOMERS, state="all", ext_id=2)["items"][0]
    assert v["orders"][0]["state"] == "matched" and v["orders"][0]["lines"][0]["alloc"][0]["jobNo"] == 1003

    # split one line between two jobs; more than the line is refused
    k = keys[0]
    matching.assign(db, JOBS, 2, entries=[{"lineKey": k, "jobId": "j2", "netOre": 5000}, {"lineKey": k, "jobId": "j3", "netOre": 5000}])
    v = matching.list_invoices(db, JOBS, CUSTOMERS, state="all", ext_id=2)["items"][0]
    line = v["orders"][0]["lines"][0]
    assert [a["netOre"] for a in line["alloc"]] == [5000, 5000] and line["unallocatedOre"] == 10000
    assert v["orders"][0]["state"] == "partial"
    try:
        matching.assign(db, JOBS, 2, entries=[{"lineKey": k, "jobId": "j2", "netOre": 25000}])
        raise AssertionError("expected an error")
    except matching.AssignError:
        pass
    for bad in ({"lineKey": "nope", "jobId": "j2"}, {"lineKey": k, "jobId": "nojob"}):
        try:
            matching.assign(db, JOBS, 2, entries=[bad]); raise AssertionError("expected an error")
        except matching.AssignError:
            pass

    # a credit reduces the job's cost; "no job" counts as decided; the job view adds it all up
    matching.assign(db, JOBS, 3, order_idx=1, job_id="j2")
    matching.assign(db, JOBS, 2, entries=[{"lineKey": keys[1], "jobId": ""}])
    cost = matching.job_costs(db, "j2", JOBS, CUSTOMERS)
    assert cost["totalOre"] == 10000 + 5000 + 5000 - 3000, cost["totalOre"]

    # a manual choice survives a re-parse that renumbers the lines, and wins over the automatic match
    matching.assign(db, JOBS, 1, entries=[{"lineKey": by[1]["orders"][0]["lines"][0]["key"], "jobId": "j1"}])
    db.execute("UPDATE ext_lines SET line_no = line_no + 10 WHERE ext_id = 1")
    v = matching.list_invoices(db, JOBS, CUSTOMERS, state="all", ext_id=1)["items"][0]
    l0 = v["orders"][0]["lines"][0]
    assert l0["method"] == "manual" and l0["alloc"][0]["jobNo"] == 1001
    assert v["orders"][0]["lines"][1]["method"] == "auto"
    # clearing the choice falls back to the automatic match
    matching.assign(db, JOBS, 1, clear_keys=[l0["key"]])
    v = matching.list_invoices(db, JOBS, CUSTOMERS, state="all", ext_id=1)["items"][0]
    assert v["orders"][0]["lines"][0]["method"] == "auto"
    # a deleted job no longer counts: the line is open again
    gone = [j for j in JOBS if j["id"] != "j3"]
    v = matching.list_invoices(db, gone, CUSTOMERS, state="all", ext_id=2)["items"][0]
    assert v["orders"][0]["lines"][0]["alloc"][0]["jobNo"] == 1002

    # ---- clean-up: ignore one order, undo it, and ignore everything open before a date
    import sqlite3
    db2 = bokforing.open_db(":memory:")
    matching.open_db(db2)
    build(db2)
    matching.assign(db2, JOBS, 3, order_idx=1, job_id="")
    r = matching.list_invoices(db2, JOBS, CUSTOMERS, state="all")
    assert {v["extId"]: v["state"] for v in r["items"]}[3] == "ignored" and r["counts"]["ignored"] == 1
    assert [v["extId"] for v in matching.list_invoices(db2, JOBS, CUSTOMERS, state="ignored")["items"]] == [3]
    assert 3 not in [v["extId"] for v in matching.list_invoices(db2, JOBS, CUSTOMERS, state="open")["items"]]
    assert 3 not in [v["extId"] for v in matching.list_invoices(db2, JOBS, CUSTOMERS, state="matched")["items"]]
    key3 = r["items"][0]["orders"][0]["lines"][0]["key"] if r["items"][0]["extId"] == 3 else [v for v in r["items"] if v["extId"] == 3][0]["orders"][0]["lines"][0]["key"]
    matching.assign(db2, JOBS, 3, clear_keys=[key3])
    assert [v for v in matching.list_invoices(db2, JOBS, CUSTOMERS, state="all")["items"] if v["extId"] == 3][0]["state"] == "unmatched"
    # invoices 2 (2026-02-02, suggested) and 3 (2026-02-03, unmatched) are open; 1 is matched automatically and stays
    assert matching.ignore_open_before(db2, JOBS, CUSTOMERS, "2026-02-03") == 1  # only invoice 2 is older than the 3rd
    st = {v["extId"]: v["state"] for v in matching.list_invoices(db2, JOBS, CUSTOMERS, state="all")["items"]}
    assert st == {1: "matched", 2: "ignored", 3: "unmatched"}, st
    assert matching.ignore_open_before(db2, JOBS, CUSTOMERS, "2027-01-01") == 1
    try:
        matching.ignore_open_before(db2, JOBS, CUSTOMERS, "yesterday"); raise AssertionError("expected an error")
    except matching.AssignError:
        pass
    assert {v["extId"]: v["state"] for v in matching.list_invoices(db2, JOBS, CUSTOMERS, state="all")["items"]}[1] == "matched"

    # ---- archive view, search, and the automatic archive after N days
    db3 = bokforing.open_db(":memory:")
    matching.open_db(db3)
    build(db3)
    assert [v["extId"] for v in matching.list_invoices(db3, JOBS, CUSTOMERS, state="archive")["items"]] == [1]
    assert [v["extId"] for v in matching.list_invoices(db3, JOBS, CUSTOMERS, state="all", q="elektroskandia")["items"]] == [3, 2]
    assert [v["extId"] for v in matching.list_invoices(db3, JOBS, CUSTOMERS, state="all", q="b2")["items"]] == [2]
    assert matching.list_invoices(db3, JOBS, CUSTOMERS, state="all", q="nothing like this")["items"] == []
    assert matching.archive_days(db3) == 0 and matching.apply_auto_archive(db3, JOBS, CUSTOMERS, today="2030-01-01") == 0
    matching.set_archive_days(db3, 30)
    assert matching.apply_auto_archive(db3, JOBS, CUSTOMERS, today="2026-02-20") == 0   # 30 days back = Jan 21: nothing older
    assert matching.apply_auto_archive(db3, JOBS, CUSTOMERS, today="2026-03-10") == 2   # Feb 8: invoices 2 and 3 are older
    assert sorted(v["extId"] for v in matching.list_invoices(db3, JOBS, CUSTOMERS, state="archive")["items"]) == [1, 2, 3]
    assert matching.list_invoices(db3, JOBS, CUSTOMERS, state="open")["items"] == []
    try:
        matching.set_archive_days(db3, -1); raise AssertionError("expected an error")
    except matching.AssignError:
        pass

    # ---- what arrived since the person last looked
    db4 = bokforing.open_db(":memory:")
    matching.open_db(db4)
    build(db4)
    for i, ts in ((1, 100), (2, 200), (3, 300)):
        db4.execute("UPDATE ext_invoices SET first_seen = ? WHERE ext_id = ?", (ts, i))
    r = matching.list_invoices(db4, JOBS, CUSTOMERS, state="all", since=150)
    assert r["new"] == {"open": 2, "matched": 0} and r["latestSeen"] == 300
    assert {v["extId"]: v["isNew"] for v in r["items"]} == {1: False, 2: True, 3: True}
    assert matching.list_invoices(db4, JOBS, CUSTOMERS, state="all", since=50)["new"] == {"open": 2, "matched": 1}
    assert matching.list_invoices(db4, JOBS, CUSTOMERS, state="all", since=0)["new"] == {"open": 0, "matched": 0}  # no baseline
    matching.assign(db4, JOBS, 3, order_idx=1, job_id="")  # archived ones are never "new work"
    assert matching.list_invoices(db4, JOBS, CUSTOMERS, state="all", since=150)["new"] == {"open": 1, "matched": 0}
    # ---- per-job summary for the job list
    db5 = bokforing.open_db(":memory:")
    matching.open_db(db5)
    build(db5)
    sm = matching.jobs_summary(db5, JOBS, CUSTOMERS)
    assert sm["j2"]["lines"] == 2 and sm["j2"]["totalOre"] == 15000 and len(sm["j2"]["keys"]) == 2 and "j1" not in sm
    matching.assign(db5, JOBS, 3, order_idx=1, job_id="")  # "no job" is not a job
    assert set(matching.jobs_summary(db5, JOBS, CUSTOMERS)) == {"j2"}
    print("ok unit tests")


def http():
    port = 18788
    tmp = tempfile.mkdtemp()
    idb = bokforing.open_db(os.path.join(tmp, "invoices.db"))
    matching.open_db(idb)
    build(idb)
    idb.close()
    token = "test-token-1234567890"
    env = dict(os.environ, SPARKLOG_TOKEN=token, SPARKLOG_DB=os.path.join(tmp, "t.db"), SPARKLOG_PORT=str(port),
               SPARKLOG_HOST="127.0.0.1", SPARKLOG_INVOICE_KEY_FILE=os.path.join(tmp, "none"))
    env.pop("SPARKLOG_INVOICE_API", None)
    proc = subprocess.Popen([sys.executable, "-I", os.path.join(HERE, "server.py")], env=env,
                            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    base = f"http://127.0.0.1:{port}"

    def call(method, path, body=None, tok=token):
        req = urllib.request.Request(base + path, data=json.dumps(body).encode() if body is not None else None, method=method,
                                     headers={"Authorization": f"Bearer {tok}"})
        return json.load(urllib.request.urlopen(req))

    try:
        for _ in range(50):
            try:
                urllib.request.urlopen(base + "/health"); break
            except Exception:
                time.sleep(0.1)
        for path in ("/invoices/list", "/invoices/job?jobId=x"):
            try:
                call("GET", path, tok="bad"); raise AssertionError("expected 401")
            except urllib.error.HTTPError as e:
                assert e.code == 401
        # push a customer and two jobs the way the app does
        sync = lambda b: json.load(urllib.request.Request and urllib.request.urlopen(urllib.request.Request(
            base + "/sync", data=json.dumps(b).encode(), headers={"Authorization": f"Bearer {token}"})))
        sync({"since": 0, "customers": [{"id": "c2", "name": "Exempelvägens Glas", "finished": False, "updatedAt": 5, "deleted": False}],
              "jobs": [{"id": "j2", "number": 1002, "customerId": "c2", "title": "Garage", "reference": "", "finished": False,
                        "updatedAt": 5, "deleted": False}]})
        out = call("GET", "/invoices/list?state=all")
        assert out["total"] == 3 and out["counts"]["matched"] == 1, out["counts"]  # the job numbered 1002 makes invoice 1 an exact match
        assert call("POST", "/invoices/assign", {"extId": 3, "orderIdx": 1, "jobId": "j2"})["ok"]
        assert call("GET", "/invoices/job?jobId=j2")["totalOre"] == 15000 - 3000
        assert call("GET", "/invoices/jobs")["jobs"]["j2"]["lines"] == 3
        try:
            call("POST", "/invoices/assign", {"extId": 3, "orderIdx": 1, "jobId": "nope"}); raise AssertionError("expected 400")
        except urllib.error.HTTPError as e:
            assert e.code == 400
        try:
            call("GET", "/invoices/pdf?id=1"); raise AssertionError("expected 404")
        except urllib.error.HTTPError as e:
            assert e.code == 404  # no checksum recorded in the mirror, so no download
        # the development reset forgets the choices made against deleted jobs but keeps the invoices
        call("POST", "/admin/reset", {"confirm": "RESET"})
        assert call("GET", "/invoices/list?state=all")["total"] == 3
        assert call("GET", "/invoices/job?jobId=j2")["totalOre"] == 0
        assert call("POST", "/invoices/assign", {"archiveDays": 45})["archiveDays"] == 45
        assert call("GET", "/invoices/list?state=archive&q=ahl")["archiveDays"] == 45
        print("ok http tests")
    finally:
        proc.terminate()


if __name__ == "__main__":
    unit()
    http()
    print("all matching tests passed")
