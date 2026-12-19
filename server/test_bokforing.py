"""Tests for the read-only accounting invoice link, against a fake accounting API."""
import hashlib
import json
import os
import sys
import tempfile
import threading
from http.server import BaseHTTPRequestHandler, HTTPServer

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import bokforing

KEY = "test-key-123"
PDF = b"%PDF-1.4 fake"
DOCS = {}          # id -> metadata dict
TEXTS = {}         # id -> text
FAIL = {"status": 0, "text_ids": set(), "calls": 0}
REQUESTS = []


class Fake(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def send(self, code, body, ctype="application/json"):
        raw = body if isinstance(body, bytes) else json.dumps(body).encode()
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def do_GET(self):
        REQUESTS.append(self.path)
        if self.headers.get("Authorization") != f"Bearer {KEY}":
            return self.send(401, {"detail": "no"})
        path, _, query = self.path.partition("?")
        q = dict(p.split("=") for p in query.split("&")) if query else {}
        if path == "/api/v1/status":
            if FAIL["status"]:
                FAIL["status"] -= 1
                return self.send(503, {"detail": "busy"})
            return self.send(200, {"status": "ok", "api_version": "1.0.0", "documents": len(DOCS)})
        if path == "/api/v1/invoices":
            ids = sorted(i for i in DOCS if i > int(q.get("after_id", 0)))
            limit = int(q.get("limit", 100))
            page = ids[:limit]
            return self.send(200, {"items": [DOCS[i] for i in page], "has_more": len(ids) > limit,
                                   "next_after_id": page[-1] if page else 0})
        parts = path.split("/")
        if len(parts) == 6 and parts[4].isdigit() and parts[5] == "text":
            i = int(parts[4])
            if i in FAIL["text_ids"]:
                return self.send(500, {"detail": "boom"})
            return self.send(200, {"id": i, "sha256": DOCS[i]["sha256"], "text": TEXTS.get(i, "")})
        if len(parts) == 6 and parts[5] == "pdf":
            return self.send(200, PDF, "application/pdf")
        self.send(404, {"detail": "nf"})


def doc(i, supplier="Ahlsell", dtype="invoice", parsed="2026-01-01T00:00:00", approved=False):
    return {"id": i, "sha256": hashlib.sha256(PDF + bytes([i % 250])).hexdigest(), "filename": f"{i}.pdf",
            "supplier": supplier, "document_type": dtype, "invoice_number": f"F{i}", "invoice_date": "2026-01-05",
            "due_date": "2026-02-04", "ocr": "123", "amount_ore": 125050, "giro": "1-2", "indexed_at": "2026-01-06",
            "parsed_at": parsed, "approved": approved, "currency": "SEK"}


def main():
    srv = HTTPServer(("127.0.0.1", 0), Fake)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    tmp = tempfile.mkdtemp()
    keyfile = os.path.join(tmp, "key")
    open(keyfile, "w").write(KEY + "\n  ")  # trailing whitespace must be stripped
    sleeps = []
    client = bokforing.Client(f"http://127.0.0.1:{srv.server_port}", keyfile, sleep=sleeps.append)
    db = bokforing.open_db(os.path.join(tmp, "invoices.db"))

    for i in range(1, 8):
        DOCS[i * 3] = doc(i * 3)          # ids are not consecutive
        TEXTS[i * 3] = f"text of {i * 3}"
    old_page = bokforing.PAGE
    bokforing.PAGE = 3                    # force several pages

    # first sync: everything arrives once, with text
    s = bokforing.sync_once(db, client, now=1000)
    assert s["seen"] == 7 and s["new"] == 7 and s["text_ok"] == 7 and not s["error"], s
    assert db.execute("SELECT COUNT(*) FROM ext_invoices").fetchone()[0] == 7
    assert db.execute("SELECT amount_ore FROM ext_invoices WHERE ext_id=3").fetchone()[0] == 125050
    assert db.execute("SELECT text FROM ext_invoices WHERE ext_id=9").fetchone()[0] == "text of 9"

    # idempotent: a second pass changes nothing and fetches no text
    n_before = len(REQUESTS)
    s = bokforing.sync_once(db, client, now=2000)
    assert s["new"] == 0 and s["changed"] == 0 and s["text_ok"] == 0, s
    assert not any("/text" in r for r in REQUESTS[n_before:])
    assert db.execute("SELECT COUNT(*) FROM ext_invoices").fetchone()[0] == 7

    # approval changes are noticed, text is not refetched for them
    DOCS[3]["approved"] = True
    s = bokforing.sync_once(db, client, now=3000)
    assert s["changed"] == 1 and s["text_ok"] == 0
    assert db.execute("SELECT approved FROM ext_invoices WHERE ext_id=3").fetchone()[0] == 1

    # improved metadata (newer parse) refetches the text
    DOCS[6]["parsed_at"] = "2026-02-02T00:00:00"
    DOCS[6]["supplier"] = "Elektroskandia"
    TEXTS[6] = "better text"
    s = bokforing.sync_once(db, client, now=4000)
    assert s["changed"] == 1 and s["text_ok"] == 1, s
    r = db.execute("SELECT supplier, text FROM ext_invoices WHERE ext_id=6").fetchone()
    assert r["supplier"] == "Elektroskandia" and r["text"] == "better text"

    # a document missing from one manifest is NOT deleted
    saved = DOCS.pop(21)
    bokforing.sync_once(db, client, now=5000)
    assert db.execute("SELECT COUNT(*) FROM ext_invoices WHERE ext_id=21").fetchone()[0] == 1
    DOCS[21] = saved

    # a failing text fetch is recorded, retried later, and does not stop the others
    DOCS[30] = doc(30); DOCS[33] = doc(33); TEXTS[30] = "t30"; TEXTS[33] = "t33"
    FAIL["text_ids"] = {30}
    s = bokforing.sync_once(db, client, now=6000)
    assert s["text_ok"] == 1 and s["text_failed"] == 1, s
    bad = db.execute("SELECT status, attempts, next_retry_at FROM ext_invoices WHERE ext_id=30").fetchone()
    assert bad["status"] == "error" and bad["attempts"] == 1 and bad["next_retry_at"] > 6000
    s = bokforing.sync_once(db, client, now=6001)          # too soon to retry
    assert s["text_failed"] == 0 and s["text_ok"] == 0
    FAIL["text_ids"] = set()
    s = bokforing.sync_once(db, client, now=bad["next_retry_at"] + 1)
    assert s["text_ok"] == 1
    assert db.execute("SELECT status, text FROM ext_invoices WHERE ext_id=30").fetchone()[:] == ("ready", "t30")

    # 5xx on the API is retried with backoff and then succeeds
    FAIL["status"] = 2
    sleeps.clear()
    assert bokforing.sync_once(db, client, now=7000)["error"] is None
    assert sleeps == [1, 2], sleeps

    # a permanently failing API is reported, nothing is touched
    FAIL["status"] = 99
    s = bokforing.sync_once(db, client, now=8000)
    assert s["error"] and "503" in s["error"]
    FAIL["status"] = 0
    assert db.execute("SELECT COUNT(*) FROM ext_invoices").fetchone()[0] == 9

    # wrong key -> readable 401 message, no retries
    bad_key = os.path.join(tmp, "badkey"); open(bad_key, "w").write("nope")
    bad_client = bokforing.Client(f"http://127.0.0.1:{srv.server_port}", bad_key, sleep=sleeps.append)
    sleeps.clear()
    s = bokforing.sync_once(db, bad_client, now=9000)
    assert "rejected the key" in s["error"] and sleeps == []
    assert "rejected the key" in bokforing.status(db)["last_error"]

    # missing key file
    try:
        bokforing.Client(f"http://127.0.0.1:{srv.server_port}", os.path.join(tmp, "nokey")).status()
        raise AssertionError("expected ApiError")
    except bokforing.ApiError as e:
        assert "API key file" in str(e)

    # PDF: checksum verified
    d = DOCS[3]
    d["sha256"] = hashlib.sha256(PDF).hexdigest()
    assert client.pdf(3, d["sha256"]) == PDF
    try:
        client.pdf(3, "0" * 64)
        raise AssertionError("expected checksum error")
    except bokforing.ApiError as e:
        assert e.code == 409

    # status summary
    st = bokforing.status(db)
    assert st["documents"] == 9 and st["byStatus"]["ready"] == 9, st

    # sample command writes one invoice per supplier
    os.environ["SPARKLOG_INVOICES_DB"] = os.path.join(tmp, "invoices.db")
    os.environ["SPARKLOG_INVOICE_API"] = f"http://127.0.0.1:{srv.server_port}"
    os.environ["SPARKLOG_INVOICE_KEY_FILE"] = keyfile
    out = os.path.join(tmp, "samples.txt")
    assert bokforing.main(["x", "sample", out, "5"]) == 0
    body = open(out).read()
    assert "=== Ahlsell" in body and "=== Elektroskandia" in body
    assert bokforing.main(["x", "check"]) == 0
    bokforing.PAGE = old_page
    print("all bokforing tests passed")


if __name__ == "__main__":
    main()
