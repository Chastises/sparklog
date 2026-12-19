"""Matching supplier-invoice lines to jobs.

Works on the local mirror (invoices.db, see bokforing.py) and the job and customer rows of the main database,
which are passed in as plain lists. Nothing here touches the accounting system.

Rules (from the integration instructions):
  * An order is only assigned automatically when its buyer reference is exactly a SparkLog job number that exists.
  * A job number inside other text, or a customer name, is only ever a *suggestion* that a person confirms.
  * Never match on amount, date, supplier, OCR or invoice number alone.
  * What a person decides (manual allocations) is stored under a key that identifies the line itself, so it
    survives a re-sync or a parser update. It always wins over automatic matching.
  * A line can be split between jobs, left unallocated, or explicitly marked as belonging to no job.
  * Credits are negative lines and reduce the cost of the job they belong to.
"""
import json
import re
import time

ALLOC_SCHEMA = """
CREATE TABLE IF NOT EXISTS ext_alloc (
    source TEXT NOT NULL DEFAULT 'belb',
    ext_id INTEGER NOT NULL,
    line_key TEXT NOT NULL,
    job_id TEXT NOT NULL DEFAULT '',   -- '' = decided: this part belongs to no job
    net_ore INTEGER NOT NULL,
    qty TEXT,
    method TEXT NOT NULL DEFAULT 'manual',
    updated_at INTEGER NOT NULL,
    PRIMARY KEY (source, ext_id, line_key, job_id)
);
"""

_TR = str.maketrans({"å": "a", "ä": "a", "ö": "o", "é": "e", "è": "e", "ü": "u", "ø": "o", "æ": "a"})


def norm(s):
    """lower case, accents folded, punctuation gone: 'Exempelvägens Glas AB.' -> 'exempelvagens glas ab'"""
    s = (s or "").lower().translate(_TR)
    return " ".join(re.sub(r"[^a-z0-9]+", " ", s).split())


def name_matches(ref, name):
    """True when one of the two names is entirely contained, word for word, in the other (at least 4 letters)."""
    a, b = norm(ref).split(), norm(name).split()
    if not a or not b:
        return False
    short, long_ = (a, b) if len(a) <= len(b) else (b, a)
    if len(" ".join(short)) < 4 or short == ["ab"]:
        return False
    return all(w in long_ for w in short)


def suggestions_for(order_refs, order_candidates, jobs, customers, limit=5):
    """Suggested jobs for one invoice order.
    order_refs: [{'field', 'value'}], order_candidates: [{'job', 'kind', 'field'}] from the parser.
    Returns (auto_job_or_None, [suggestion dicts], [notes]).
    A suggestion is {'jobId', 'jobNo', 'title', 'customer', 'kind': 'exact'|'embedded'|'name'}."""
    by_no = {j["number"]: j for j in jobs if j["number"] and not j.get("deleted")}
    cust = {c["id"]: c for c in customers}
    out, notes, auto = [], [], None

    def entry(j, kind):
        return {"jobId": j["id"], "jobNo": j["number"], "title": j.get("title") or "",
                "customer": (cust.get(j.get("customerId")) or {}).get("name", ""), "kind": kind}

    for c in order_candidates or []:
        j = by_no.get(c["job"])
        if not j:
            notes.append(f"the reference points at job #{c['job']}, which does not exist")
            continue
        if c["kind"] == "exact":
            auto = auto or j
            out.append(entry(j, "exact"))
        else:
            out.append(entry(j, "embedded"))
    seen = {s["jobId"] for s in out}
    if auto is None:
        for r in order_refs or []:
            value = r.get("value", "")
            if not re.search(r"[A-Za-zÅÄÖåäö]{3}", value):
                continue
            for c in customers:
                if c.get("deleted") or not name_matches(value, c.get("name", "")):
                    continue
                theirs = sorted((j for j in jobs if j.get("customerId") == c["id"] and not j.get("deleted")),
                                key=lambda j: (bool(j.get("finished")), -(j["number"] or 0)))
                for j in theirs[:limit]:
                    if j["id"] not in seen:
                        seen.add(j["id"])
                        out.append(entry(j, "name"))
    return (auto["id"] if auto else None), out[:limit * 2], notes


def line_key(order_no, article, qty, net_ore, nth):
    """Identifies an invoice line independently of its position, so a re-parse keeps manual choices."""
    import hashlib
    base = f"{order_no or ''}|{article or ''}|{qty or ''}|{net_ore}"
    return hashlib.sha1(base.encode("utf-8")).hexdigest()[:12] + f"-{nth}"


def line_keys(order_no, lines):
    """[(key, line)] with duplicates (same article, qty and amount twice on an order) numbered 0, 1, ..."""
    seen, out = {}, []
    for l in lines:
        base = (order_no, l["article"], l["qty"], l["net_ore"])
        n = seen.get(base, 0)
        seen[base] = n + 1
        out.append((line_key(order_no, l["article"], l["qty"], l["net_ore"], n), l))
    return out


def open_db(db):
    db.executescript(ALLOC_SCHEMA)
    return db


# ---------------------------------------------------------------- reading

def _orders(db, ext_id):
    return db.execute("SELECT * FROM ext_orders WHERE source='belb' AND ext_id=? ORDER BY idx", (ext_id,)).fetchall()


def _lines(db, ext_id, idx):
    return db.execute("SELECT * FROM ext_lines WHERE source='belb' AND ext_id=? AND order_idx=? ORDER BY line_no",
                      (ext_id, idx)).fetchall()


def _alloc(db, ext_id):
    rows = db.execute("SELECT line_key, job_id, net_ore, qty, method FROM ext_alloc WHERE source='belb' AND ext_id=?",
                      (ext_id,)).fetchall()
    out = {}
    for r in rows:
        out.setdefault(r["line_key"], []).append(dict(r))
    return out


def invoice_view(db, inv, jobs, customers):
    """One mirrored document with its orders, lines, suggestions and who each line is allocated to."""
    ext_id = inv["ext_id"]
    manual = _alloc(db, ext_id)
    jobs_by_id = {j["id"]: j for j in jobs}
    view = {
        "extId": ext_id, "supplier": inv["parse_supplier"] or inv["supplier"], "invoiceNumber": inv["invoice_number"],
        "invoiceDate": inv["invoice_date"], "firstSeen": inv["first_seen"], "type": inv["document_type"], "parseStatus": inv["parse_status"],
        "warnings": json.loads(inv["parse_warnings"] or "[]"), "netOre": inv["net_ore"], "linesNetOre": inv["lines_net_ore"],
        "orders": [],
    }
    for o in _orders(db, ext_id):
        refs = json.loads(o["refs"] or "[]")
        cands = json.loads(o["job_candidates"] or "[]")
        auto_job, sugg, notes = suggestions_for(refs, cands, jobs, customers)
        lines, allocated, total = [], 0, 0
        for key, l in line_keys(o["order_no"], [dict(x) for x in _lines(db, ext_id, o["idx"])]):
            rows = [a for a in manual.get(key, []) if not a["job_id"] or a["job_id"] in jobs_by_id]  # deleted job: undecided
            if rows:
                method = "manual"
                alloc = rows
            elif auto_job:
                method = "auto"
                alloc = [{"job_id": auto_job, "net_ore": l["net_ore"], "qty": l["qty"], "method": "auto"}]
            else:
                method, alloc = "none", []
            entries = []
            for a in alloc:
                j = jobs_by_id.get(a["job_id"])
                entries.append({"jobId": a["job_id"], "jobNo": j["number"] if j else None, "netOre": a["net_ore"],
                                "qty": a["qty"], "method": a["method"]})
            done = sum(a["net_ore"] for a in alloc)
            total += l["net_ore"]
            allocated += done
            lines.append({"key": key, "lineNo": l["line_no"], "article": l["article"], "eNumber": l["e_number"],
                          "description": l["description"], "qty": l["qty"], "unit": l["unit"], "unitPrice": l["unit_price"],
                          "discount": l["discount"], "netOre": l["net_ore"], "kind": l["kind"], "method": method,
                          "alloc": entries, "unallocatedOre": l["net_ore"] - done})
        if lines and all(x["unallocatedOre"] == 0 and x["alloc"] and all(a["jobId"] == "" for a in x["alloc"]) for x in lines):
            state = "ignored"  # decided: not a cost of any job (already invoiced, private, not needed)
        elif lines and all(x["unallocatedOre"] == 0 for x in lines):
            state = "matched"
        elif any(x["alloc"] for x in lines):
            state = "partial"
        elif sugg:
            state = "suggested"
        else:
            state = "unmatched"
        view["orders"].append({"idx": o["idx"], "orderNo": o["order_no"], "refs": refs, "suggestions": sugg, "notes": notes,
                               "state": state, "netOre": o["order_net_ore"], "linesNetOre": total,
                               "allocatedOre": allocated, "lines": lines})
    return view


def list_invoices(db, jobs, customers, state="open", limit=30, offset=0, ext_id=None, q=None, since=0):
    """state: 'open' (needs a decision), 'archive' (handled: matched or not for any job), 'matched', 'ignored' (decided: no
    job), 'failed' (could not be read properly) or 'all'. q: only invoices whose supplier, number, order, reference or
    lines contain this text. since: the person's last-seen marker (a firstSeen value); invoices that arrived after it are
    flagged isNew and counted in 'new'. 0 = no baseline yet, nothing is new."""
    where, args = ["document_type IN ('invoice','credit','unknown')", "parse_status IN ('ok','mismatch','no_totals','no_lines')"], []
    if ext_id is not None:
        where, args = ["ext_id = ?"], [ext_id]
    rows = db.execute(f"SELECT * FROM ext_invoices WHERE source='belb' AND {' AND '.join(where)} "
                      "ORDER BY COALESCE(invoice_date, '') DESC, ext_id DESC", args).fetchall()
    counts = {"matched": 0, "partial": 0, "suggested": 0, "unmatched": 0, "ignored": 0, "failed": 0}
    new = {"open": 0, "matched": 0}
    latest = max([r["first_seen"] or 0 for r in rows] or [0])
    views = []
    for r in rows:
        if r["parse_status"] != "ok":
            counts["failed"] += 1  # mismatches and unreadable documents are visible, never hidden
        v = invoice_view(db, r, jobs, customers)
        if not v["orders"]:
            continue
        states = {o["state"] for o in v["orders"]}
        worst = next(s for s in ("unmatched", "suggested", "partial", "matched", "ignored") if s in states)
        v["state"] = worst
        v["isNew"] = bool(since) and (v["firstSeen"] or 0) > since
        if v["isNew"] and worst != "ignored":
            new["matched" if worst == "matched" else "open"] += 1
        counts[worst] += 1
        views.append(v)
    if ext_id is None:
        if state == "open":
            views = [v for v in views if v["state"] not in ("matched", "ignored")]
        elif state == "archive":
            views = [v for v in views if v["state"] in ("matched", "ignored")]
        elif state in ("matched", "ignored"):
            views = [v for v in views if v["state"] == state]
        elif state == "failed":
            views = [v for v in views if v["parseStatus"] != "ok"]
        needle = norm(q or "")
        if needle:
            views = [v for v in views if needle in norm(" ".join(
                [v["supplier"] or "", v["invoiceNumber"] or "", v["invoiceDate"] or ""] +
                [f"{o['orderNo'] or ''} " + " ".join(r["value"] for r in o["refs"]) + " " +
                 " ".join(f"{l['description'] or ''} {l['article'] or ''}" for l in o["lines"]) for o in v["orders"]]))]
    return {"counts": counts, "new": new, "latestSeen": latest, "total": len(views), "items": views[offset:offset + limit]}


def job_costs(db, job_id, jobs, customers):
    """Every invoice line allocated to a job (manual choices and exact-number matches), for the job's cost view."""
    out, total = [], 0
    for r in db.execute("SELECT * FROM ext_invoices WHERE source='belb' AND parse_status IN ('ok','mismatch','no_totals') "
                        "AND document_type IN ('invoice','credit','unknown')").fetchall():
        v = invoice_view(db, r, jobs, customers)
        for o in v["orders"]:
            for l in o["lines"]:
                for a in l["alloc"]:
                    if a["jobId"] == job_id:
                        total += a["netOre"]
                        out.append({"extId": v["extId"], "supplier": v["supplier"], "invoiceNumber": v["invoiceNumber"],
                                    "invoiceDate": v["invoiceDate"], "orderNo": o["orderNo"], "lineKey": l["key"],
                                    "article": l["article"], "eNumber": l["eNumber"], "description": l["description"],
                                    "qty": l["qty"], "unit": l["unit"], "unitPrice": l["unitPrice"], "kind": l["kind"],
                                    "netOre": a["netOre"], "method": a["method"], "parseStatus": v["parseStatus"]})
    return {"jobId": job_id, "totalOre": total, "lines": out}


# ---------------------------------------------------------------- writing

class AssignError(Exception):
    pass


def assign(db, jobs, ext_id, entries=None, order_idx=None, job_id=None, clear_keys=None, now=None):
    """Store a person's decisions.
    entries: [{'lineKey', 'jobId' ('' = no job), 'netOre' (default: the whole line), 'qty'}]; several entries for one
      line split it, and they replace everything stored for that line before.
    order_idx + job_id: shortcut for 'every line of this order goes to this job'.
    clear_keys: lines whose manual choice is removed (they fall back to automatic matching / open)."""
    now = int(now if now is not None else time.time())
    valid_jobs = {j["id"] for j in jobs if not j.get("deleted")}
    inv = db.execute("SELECT 1 FROM ext_invoices WHERE source='belb' AND ext_id=?", (ext_id,)).fetchone()
    if not inv:
        raise AssignError("unknown invoice")
    keys = {}
    for o in _orders(db, ext_id):
        for k, l in line_keys(o["order_no"], [dict(x) for x in _lines(db, ext_id, o["idx"])]):
            keys[k] = (o["idx"], l)
    entries = list(entries or [])
    if order_idx is not None:
        if job_id is None:
            raise AssignError("jobId is required with orderIdx")
        entries += [{"lineKey": k, "jobId": job_id} for k, (idx, _) in keys.items() if idx == order_idx]
        if not any(idx == order_idx for idx, _ in keys.values()):
            raise AssignError("unknown order")
    per_line = {}
    for e in entries:
        k = e.get("lineKey")
        if k not in keys:
            raise AssignError(f"unknown line {k}")
        j = e.get("jobId") or ""
        if j and j not in valid_jobs:
            raise AssignError("unknown job")
        line = keys[k][1]
        net = int(e["netOre"]) if e.get("netOre") is not None else line["net_ore"]
        per_line.setdefault(k, []).append({"job_id": j, "net_ore": net, "qty": e.get("qty") or (line["qty"] if len(
            [x for x in entries if x.get("lineKey") == k]) == 1 else None)})
    for k, rows in per_line.items():
        full = keys[k][1]["net_ore"]
        total = sum(r["net_ore"] for r in rows)
        if abs(total) > abs(full) or (total and full and (total > 0) != (full > 0)):
            raise AssignError("the parts of a line cannot add up to more than the line")
        if len({r["job_id"] for r in rows}) != len(rows):
            raise AssignError("the same job appears twice for one line")
    for k in clear_keys or []:
        if k not in keys:
            raise AssignError(f"unknown line {k}")
    with db:
        for k, rows in per_line.items():
            db.execute("DELETE FROM ext_alloc WHERE source='belb' AND ext_id=? AND line_key=?", (ext_id, k))
            for r in rows:
                db.execute("INSERT INTO ext_alloc (ext_id, line_key, job_id, net_ore, qty, method, updated_at) "
                           "VALUES (?,?,?,?,?,'manual',?)", (ext_id, k, r["job_id"], r["net_ore"], r["qty"], now))
        for k in clear_keys or []:
            db.execute("DELETE FROM ext_alloc WHERE source='belb' AND ext_id=? AND line_key=?", (ext_id, k))
    return {"ok": True, "lines": len(per_line) + len(clear_keys or [])}


def ignore_open_before(db, jobs, customers, before, now=None):
    """Clean-up for old orders nobody will ever match: every order that still has no job and is dated before
    `before` (yyyy-mm-dd) is marked 'not for any job'. Orders with a job, a partial choice or no date are left alone,
    and everything stays reversible (the Ignored list). Returns how many invoices changed."""
    if not re.fullmatch(r"\d{4}-\d\d-\d\d", before or ""):
        raise AssignError("give the date as yyyy-mm-dd")
    changed = 0
    for r in db.execute("SELECT * FROM ext_invoices WHERE source='belb' AND invoice_date IS NOT NULL AND invoice_date != '' "
                        "AND invoice_date < ? AND document_type IN ('invoice','credit','unknown') "
                        "AND parse_status IN ('ok','mismatch','no_totals')", (before,)).fetchall():
        v = invoice_view(db, r, jobs, customers)
        hit = False
        for o in v["orders"]:
            if o["state"] in ("unmatched", "suggested"):
                assign(db, jobs, r["ext_id"], order_idx=o["idx"], job_id="", now=now)
                hit = True
        changed += hit
    return changed


def archive_days(db):
    """Open invoices older than this many days are archived automatically (0 = never)."""
    row = db.execute("SELECT value FROM ext_sync_state WHERE key = 'archive_days'").fetchone()
    try:
        return max(0, int(row[0])) if row else 0
    except (TypeError, ValueError):
        return 0


def set_archive_days(db, days):
    days = int(days)
    if days < 0 or days > 3650:
        raise AssignError("days must be between 0 and 3650")
    with db:
        db.execute("INSERT OR REPLACE INTO ext_sync_state (key, value) VALUES ('archive_days', ?)", (str(days),))
    return days


def apply_auto_archive(db, jobs, customers, today=None):
    """Archives open invoices older than the chosen number of days. Cheap to call often. Returns how many changed."""
    days = archive_days(db)
    if not days:
        return 0
    import datetime
    base = datetime.date.fromisoformat(today) if today else datetime.date.today()
    return ignore_open_before(db, jobs, customers, (base - datetime.timedelta(days=days)).isoformat())


def jobs_summary(db, jobs, customers):
    """For the job list: per job, how many invoice lines are allocated to it, their total, and the line keys
    ('extId:lineKey') so the app can tell which ones are not yet in the job's materials."""
    out = {}
    for r in db.execute("SELECT * FROM ext_invoices WHERE source='belb' AND parse_status IN ('ok','mismatch','no_totals') "
                        "AND document_type IN ('invoice','credit','unknown')").fetchall():
        v = invoice_view(db, r, jobs, customers)
        for o in v["orders"]:
            for l in o["lines"]:
                for a in l["alloc"]:
                    if a["jobId"]:
                        e = out.setdefault(a["jobId"], {"lines": 0, "totalOre": 0, "keys": []})
                        e["lines"] += 1
                        e["totalOre"] += a["netOre"]
                        e["keys"].append(f"{v['extId']}:{l['key']}")
    return out
