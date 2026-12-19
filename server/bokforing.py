"""Read-only link to the accounting system's Invoice API.

The accounting system owns the supplier invoices (it fetches them from email, stores the PDFs,
extracts text and metadata). SparkLog only *reads* them through the API and keeps its own mirror
of the metadata and text in `invoices.db`, so matching them to jobs never touches the accounting
system. Nothing here writes to the accounting system, and absent documents are never deleted.

Settings (environment):
  SPARKLOG_INVOICE_API       base URL, default https://invoice-api.lan
  SPARKLOG_INVOICE_KEY_FILE  default /etc/sparklog/secrets/invoice_api_key (read here, never logged)
  SPARKLOG_INVOICE_INTERVAL  seconds between syncs, default 300
  SPARKLOG_INVOICES_DB       default invoices.db next to the main database

Run by hand (see `sparklog-invoices`):
  python3 bokforing.py check              test the connection, count documents by supplier and type
  python3 bokforing.py sync               run one sync into the local mirror
  python3 bokforing.py find TEXT          list documents containing TEXT
  python3 bokforing.py show ID            print one document's stored text
  python3 bokforing.py parse-report [N] [--lines]   how well the parsers read the mirrored invoices (counts, no text)
  python3 bokforing.py sample FILE [N]    write the text of one invoice per supplier (max N) to FILE

TLS verification is always on. Invoice text is never written to the log.
"""
import hashlib
import json
import re
import os
import socket
import sqlite3
import ssl
import sys
import threading
import time
import urllib.error
import urllib.request

import supplier_parse

DEFAULT_BASE = "https://invoice-api.lan"
DEFAULT_KEY_FILE = "/etc/sparklog/secrets/invoice_api_key"
PAGE = 500
TEXT_BUDGET = 200  # documents whose text is fetched per sync cycle, so one cycle stays short
RETRY_BACKOFF = (1, 2, 4)  # seconds between attempts on 5xx / connection trouble


def log(msg):
    print(f"[invoices] {msg}", flush=True)


class ApiError(Exception):
    """A readable reason the accounting API could not be used."""

    def __init__(self, message, code=None):
        super().__init__(message)
        self.code = code


HTTP_MESSAGES = {
    401: "The accounting API rejected the key. Check /etc/sparklog/secrets/invoice_api_key.",
    403: "The accounting API refused this server (network or access policy).",
    404: "Not found on the accounting API (document or endpoint missing).",
    409: "The accounting API reports a PDF integrity failure. The PDF was not imported.",
    422: "The accounting API says the request parameters are invalid.",
}


class Client:
    def __init__(self, base=None, key_file=None, sleep=time.sleep, timeout=30):
        self.base = (base or os.environ.get("SPARKLOG_INVOICE_API") or DEFAULT_BASE).rstrip("/")
        self.key_file = key_file or os.environ.get("SPARKLOG_INVOICE_KEY_FILE") or DEFAULT_KEY_FILE
        self.sleep = sleep
        self.timeout = timeout

    def _key(self):
        try:
            with open(self.key_file, "r", encoding="utf-8") as f:
                key = f.read().strip()
        except OSError as e:
            raise ApiError(f"Cannot read the API key file {self.key_file}: {e.strerror or e}")
        if not key:
            raise ApiError(f"The API key file {self.key_file} is empty")
        return key

    def request(self, path):
        """GET path, returns bytes. Retries 5xx and connection trouble a few times; other errors raise at once."""
        req = urllib.request.Request(self.base + path, headers={"Authorization": f"Bearer {self._key()}"})
        last = None
        for attempt in range(len(RETRY_BACKOFF) + 1):
            try:
                with urllib.request.urlopen(req, timeout=self.timeout) as resp:
                    return resp.read()
            except urllib.error.HTTPError as e:
                if 500 <= e.code <= 599:
                    last = ApiError(f"The accounting API returned {e.code}", e.code)
                else:
                    raise ApiError(HTTP_MESSAGES.get(e.code, f"The accounting API returned {e.code}"), e.code)
            except urllib.error.URLError as e:
                reason = e.reason
                if isinstance(reason, ssl.SSLError):
                    # never retried and never bypassed: the certificate must be fixed, not skipped
                    raise ApiError(f"TLS verification failed for {self.base}: {reason}")
                if isinstance(reason, socket.gaierror):
                    raise ApiError(f"Cannot resolve the host in {self.base} (check /etc/hosts): {reason}")
                last = ApiError(f"Cannot connect to {self.base}: {reason}")
            except (TimeoutError, socket.timeout):
                last = ApiError("The accounting API timed out")
            if attempt < len(RETRY_BACKOFF):
                self.sleep(RETRY_BACKOFF[attempt])
        raise last

    def get_json(self, path):
        try:
            return json.loads(self.request(path))
        except ValueError as e:
            raise ApiError(f"The accounting API sent something that is not JSON: {e}")

    def status(self):
        return self.get_json("/api/v1/status")

    def manifest(self):
        """Every document's metadata, paged. Document ids are not assumed to be consecutive."""
        cursor = 0
        while True:
            page = self.get_json(f"/api/v1/invoices?after_id={cursor}&limit={PAGE}")
            yield from page.get("items", [])
            if not page.get("has_more"):
                return
            nxt = page.get("next_after_id", 0)
            if nxt <= cursor:
                raise ApiError("The accounting API sent an invalid pagination cursor")
            cursor = nxt

    def text(self, doc_id):
        return self.get_json(f"/api/v1/invoices/{int(doc_id)}/text").get("text") or ""

    def pdf(self, doc_id, expected_sha256):
        data = self.request(f"/api/v1/invoices/{int(doc_id)}/pdf")
        if hashlib.sha256(data).hexdigest() != expected_sha256:
            raise ApiError("PDF checksum mismatch, not imported", 409)
        if not data.startswith(b"%PDF"):
            raise ApiError("The document is not a PDF, not imported")
        return data


# ---------------------------------------------------------------- local mirror

SCHEMA = """
CREATE TABLE IF NOT EXISTS ext_invoices (
    source TEXT NOT NULL DEFAULT 'belb',
    ext_id INTEGER NOT NULL,
    sha256 TEXT,
    filename TEXT,
    supplier TEXT,
    document_type TEXT,
    invoice_number TEXT,
    invoice_date TEXT,
    due_date TEXT,
    amount_ore INTEGER,
    currency TEXT,
    approved INTEGER NOT NULL DEFAULT 0,
    indexed_at TEXT,
    parsed_at TEXT,
    text TEXT,
    text_fetched_at INTEGER,
    text_sha256 TEXT,
    status TEXT NOT NULL DEFAULT 'new',
    error TEXT,
    attempts INTEGER NOT NULL DEFAULT 0,
    next_retry_at INTEGER NOT NULL DEFAULT 0,
    first_seen INTEGER NOT NULL,
    last_seen INTEGER NOT NULL,
    updated_at INTEGER NOT NULL,
    PRIMARY KEY (source, ext_id)
);
CREATE INDEX IF NOT EXISTS ext_invoices_sha ON ext_invoices (sha256);
CREATE TABLE IF NOT EXISTS ext_orders (
    source TEXT NOT NULL DEFAULT 'belb',
    ext_id INTEGER NOT NULL,
    idx INTEGER NOT NULL,
    order_no TEXT,
    refs TEXT,
    job_candidates TEXT,
    order_net_ore INTEGER,
    extra_ore INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (source, ext_id, idx)
);
CREATE TABLE IF NOT EXISTS ext_lines (
    source TEXT NOT NULL DEFAULT 'belb',
    ext_id INTEGER NOT NULL,
    order_idx INTEGER NOT NULL,
    line_no INTEGER NOT NULL,
    article TEXT,
    e_number TEXT,
    description TEXT,
    qty TEXT,
    unit TEXT,
    unit_price TEXT,
    discount TEXT,
    net_ore INTEGER NOT NULL,
    raw TEXT,
    kind TEXT NOT NULL DEFAULT 'item',
    PRIMARY KEY (source, ext_id, order_idx, line_no)
);
CREATE TABLE IF NOT EXISTS ext_sync_state (key TEXT PRIMARY KEY, value TEXT);
"""

META_FIELDS = ("sha256", "filename", "supplier", "document_type", "invoice_number", "invoice_date",
               "due_date", "amount_ore", "currency", "approved", "indexed_at", "parsed_at")


PARSE_COLUMNS = (("parse_status", "TEXT"), ("parse_version", "INTEGER"), ("parse_supplier", "TEXT"),
                 ("parse_warnings", "TEXT"), ("parsed_at_ts", "INTEGER"), ("net_ore", "INTEGER"),
                 ("vat_ore", "INTEGER"), ("lines_net_ore", "INTEGER"))


def open_db(path):
    db = sqlite3.connect(path, timeout=30)
    db.row_factory = sqlite3.Row
    db.executescript(SCHEMA)
    have = {r["name"] for r in db.execute("PRAGMA table_info(ext_invoices)")}
    for col, typ in PARSE_COLUMNS:  # added after the first release
        if col not in have:
            db.execute(f"ALTER TABLE ext_invoices ADD COLUMN {col} {typ}")
    if "kind" not in {r["name"] for r in db.execute("PRAGMA table_info(ext_lines)")}:
        db.execute("ALTER TABLE ext_lines ADD COLUMN kind TEXT NOT NULL DEFAULT 'item'")
    return db


def parse_pending(db, now=None, force=False):
    """Read the lines and references out of every document whose text is new, changed, or was read by an
    older parser. Replaces that document's orders and lines in one transaction. Returns how many were parsed."""
    now = int(now if now is not None else time.time())
    where = "text_fetched_at IS NOT NULL AND text IS NOT NULL" + ("" if force else
            " AND (parsed_at_ts IS NULL OR parse_version IS NOT ? OR text_fetched_at > parsed_at_ts)")
    rows = db.execute(f"SELECT ext_id, supplier, document_type, text FROM ext_invoices WHERE {where}",
                      () if force else (supplier_parse.PARSE_VERSION,)).fetchall()
    for r in rows:
        doc = supplier_parse.parse_document(r["supplier"], r["document_type"], r["text"])
        db.execute("DELETE FROM ext_orders WHERE source='belb' AND ext_id=?", (r["ext_id"],))
        db.execute("DELETE FROM ext_lines WHERE source='belb' AND ext_id=?", (r["ext_id"],))
        for oi, o in enumerate(doc["orders"], 1):
            db.execute("INSERT INTO ext_orders (ext_id, idx, order_no, refs, job_candidates, order_net_ore, extra_ore) "
                       "VALUES (?,?,?,?,?,?,?)",
                       (r["ext_id"], oi, o["order_no"], json.dumps(o["refs"], ensure_ascii=False),
                        json.dumps(o.get("job_candidates", [])), o["order_net_ore"], o["extra_ore"]))
            for l in o["lines"]:
                db.execute("INSERT INTO ext_lines (ext_id, order_idx, line_no, article, e_number, description, qty, unit, "
                           "unit_price, discount, net_ore, raw, kind) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                           (r["ext_id"], oi, l["line_no"], l["article"], l["e_number"], l["description"], l["qty"],
                            l["unit"], l["unit_price"], l["discount"], l["net_ore"], l["raw"], l["kind"]))
        db.execute("UPDATE ext_invoices SET parse_status=?, parse_version=?, parse_supplier=?, parse_warnings=?, "
                   "parsed_at_ts=?, net_ore=?, vat_ore=?, lines_net_ore=? WHERE source='belb' AND ext_id=?",
                   (doc["status"], supplier_parse.PARSE_VERSION, doc["supplier"], json.dumps(doc["warnings"][:20]), now,
                    doc["net_ore"], doc["vat_ore"], doc["lines_net_ore"], r["ext_id"]))
    db.commit()
    return len(rows)


def fingerprint(text):
    """The first line of a document with numbers masked, e.g. 'SAMMANDRAGS-FAKTURA Anges vid betalning! Sida #'."""
    for line in (text or "").split("\n"):
        if line.strip():
            return re.sub(r"\d+", "#", re.sub(r"\s+", " ", line.strip()))[:50]
    return "(empty)"


IGNORED_COMPANIES = {"NVS EL"}  # known, and not a material supplier


def company_names(db, cond, top=15):
    """Company-like names (ending in AB, HB, KB...) most often found in the matching documents. Names that appear in
    most of ALL documents are the business's own and are left out."""
    rx = re.compile(r"\b([A-ZÅÄÖ][\wÅÄÖåäö&.\-]*(?: [A-ZÅÄÖ0-9][\wÅÄÖåäö&.\-]*){0,3}) (?:AB|HB|KB|Aktiebolag)\b")
    total = db.execute("SELECT COUNT(*) FROM ext_invoices WHERE text IS NOT NULL").fetchone()[0] or 1
    overall, here = {}, {}
    sel = {r["ext_id"] for r in db.execute(f"SELECT ext_id FROM ext_invoices WHERE {cond}")}
    for r in db.execute("SELECT ext_id, text FROM ext_invoices WHERE text IS NOT NULL"):
        found = {m.group(1).upper() for m in rx.finditer(r["text"])}
        for f in found:
            overall[f] = overall.get(f, 0) + 1
            if r["ext_id"] in sel:
                here[f] = here.get(f, 0) + 1
    rows = [(f, n) for f, n in here.items() if overall[f] < 0.4 * total and f not in IGNORED_COMPANIES]
    return [(k, n) for k, n in sorted(rows, key=lambda kv: -kv[1])[:top]]


def parse_report(db, failures=0, with_lines=False):
    """Counts only (no invoice text): how well the parsers read the mirrored documents."""
    out = []
    rows = db.execute("SELECT COALESCE(parse_supplier, supplier, '(unknown)') AS sup, parse_status AS st, COUNT(*) AS n "
                      "FROM ext_invoices WHERE text IS NOT NULL GROUP BY 1, 2 ORDER BY 1, 2").fetchall()
    cur = None
    for r in rows:
        if r["sup"] != cur:
            cur = r["sup"]
            out.append(f"\n{cur}")
        out.append(f"  {r['n']:4d}  {r['st']}")
    refs = {"exact job number": 0, "job number inside text": 0, "text only": 0, "no reference": 0}
    for o in db.execute("SELECT refs, job_candidates FROM ext_orders").fetchall():
        cands = json.loads(o["job_candidates"] or "[]")
        if any(c["kind"] == "exact" for c in cands):
            refs["exact job number"] += 1
        elif cands:
            refs["job number inside text"] += 1
        elif json.loads(o["refs"] or "[]"):
            refs["text only"] += 1
        else:
            refs["no reference"] += 1
    out.append("\nOrders by what the buyer reference contains:")
    out += [f"  {n:4d}  {k}" for k, n in refs.items()]
    # what the documents we skip actually are (heading line only, numbers masked)
    for label, cond in (("Elektroskandia documents not read as invoices", "parse_supplier = 'Elektroskandia' AND parse_status = 'skipped_unknown'"),
                        ("Documents without a known supplier, typed invoice or unknown",
                         "parse_status = 'skipped_supplier' AND COALESCE(parse_supplier, supplier) IS NULL AND document_type IN ('invoice', 'unknown')")):
        kinds = {}
        for r in db.execute(f"SELECT text FROM ext_invoices WHERE {cond}"):
            k = fingerprint(r["text"])
            kinds[k] = kinds.get(k, 0) + 1
        if kinds:
            out.append(f"\n{label} (first line, numbers masked):")
            out += [f"  {n:4d}  {k}" for k, n in sorted(kinds.items(), key=lambda kv: -kv[1])[:12]]
    cond = ("parse_status = 'skipped_supplier' AND COALESCE(parse_supplier, supplier) IS NULL "
            "AND document_type IN ('invoice', 'unknown')")
    names = company_names(db, cond)
    if names:
        out.append("\nCompany names in those documents (in how many):")
        out += [f"  {n:4d}  {k}" for k, n in names]
    if failures:
        out.append("\nProblem documents (id, supplier, status, warnings):")
        for r in db.execute("SELECT ext_id, COALESCE(parse_supplier, supplier) AS sup, parse_status AS st, parse_warnings AS w "
                            "FROM ext_invoices WHERE parse_status IN ('mismatch','no_lines','no_totals','error') "
                            "ORDER BY ext_id DESC LIMIT ?", (failures,)):
            warns = json.loads(r["w"] or "[]")
            if not with_lines:  # unreadable product lines are only shown when asked for
                warns = [("unreadable line" if w.startswith("unreadable line:") else w) for w in warns]
            out.append(f"  #{r['ext_id']}  {r['sup']}  {r['st']}")
            out += [f"        {w}" for w in warns]
    return "\n".join(out)


def _meta(item):
    out = {k: item.get(k) for k in META_FIELDS}
    out["approved"] = 1 if item.get("approved") else 0
    if out["amount_ore"] is not None:
        out["amount_ore"] = int(out["amount_ore"])  # integer öre, never floats
    return out


def set_state(db, **kv):
    for k, v in kv.items():
        db.execute("INSERT INTO ext_sync_state (key, value) VALUES (?, ?) "
                   "ON CONFLICT(key) DO UPDATE SET value = excluded.value", (k, json.dumps(v)))


def get_state(db):
    return {r["key"]: json.loads(r["value"]) for r in db.execute("SELECT key, value FROM ext_sync_state")}


def sync_once(db, client, now=None, text_budget=TEXT_BUDGET):
    """One full pass: manifest scan, upsert metadata, fetch missing/changed text. Idempotent.

    Returns a summary dict. If the API cannot be used at all nothing is changed except the recorded
    error. A single failing document is recorded on that document and retried later; it never stops
    the pass. Documents missing from a manifest are never deleted."""
    now = int(now if now is not None else time.time())
    summary = {"seen": 0, "new": 0, "changed": 0, "text_ok": 0, "text_failed": 0, "error": None}
    try:
        api = client.status()
        items = list(client.manifest())
    except ApiError as e:
        summary["error"] = str(e)
        set_state(db, last_error=str(e), last_attempt=now)
        db.commit()
        return summary

    for item in items:
        if "id" not in item:
            continue
        summary["seen"] += 1
        ext_id = int(item["id"])
        meta = _meta(item)
        row = db.execute("SELECT * FROM ext_invoices WHERE source = 'belb' AND ext_id = ?", (ext_id,)).fetchone()
        if row is None:
            cols = ", ".join(META_FIELDS)
            marks = ", ".join("?" for _ in META_FIELDS)
            db.execute(
                f"INSERT INTO ext_invoices (source, ext_id, {cols}, first_seen, last_seen, updated_at) "
                f"VALUES ('belb', ?, {marks}, ?, ?, ?)",
                (ext_id, *[meta[k] for k in META_FIELDS], now, now, now))
            summary["new"] += 1
            continue
        changed = any(row[k] != meta[k] for k in META_FIELDS)
        sets = ", ".join(f"{k} = ?" for k in META_FIELDS)
        # a new checksum or newer parse means the text may have changed too: fetch it again
        refetch = row["sha256"] != meta["sha256"] or row["parsed_at"] != meta["parsed_at"]
        db.execute(
            f"UPDATE ext_invoices SET {sets}, last_seen = ?" + (", updated_at = ?" if changed else "") +
            (", status = 'new', attempts = 0, next_retry_at = 0" if refetch else "") +
            " WHERE source = 'belb' AND ext_id = ?",
            (*[meta[k] for k in META_FIELDS], now, *((now,) if changed else ()), ext_id))
        if changed:
            summary["changed"] += 1
    db.commit()

    due = db.execute(
        "SELECT ext_id, sha256 FROM ext_invoices WHERE source = 'belb' AND next_retry_at <= ? AND "
        "status != 'ready' ORDER BY ext_id LIMIT ?", (now, text_budget)).fetchall()
    for row in due:
        try:
            text = client.text(row["ext_id"])
        except ApiError as e:
            attempts = db.execute("SELECT attempts FROM ext_invoices WHERE source='belb' AND ext_id=?",
                                  (row["ext_id"],)).fetchone()["attempts"] + 1
            wait = min(60 * 2 ** attempts, 6 * 3600)
            db.execute("UPDATE ext_invoices SET status='error', error=?, attempts=?, next_retry_at=? "
                       "WHERE source='belb' AND ext_id=?", (str(e)[:300], attempts, now + wait, row["ext_id"]))
            summary["text_failed"] += 1
            if e.code in (401, 403):  # a configuration problem: stop hammering the API this cycle
                summary["error"] = str(e)
                break
            continue
        db.execute("UPDATE ext_invoices SET text=?, text_fetched_at=?, text_sha256=?, status='ready', error=NULL, "
                   "attempts=0, next_retry_at=0 WHERE source='belb' AND ext_id=?",
                   (text, now, row["sha256"], row["ext_id"]))
        summary["text_ok"] += 1
    parse_pending(db, now)
    set_state(db, last_attempt=now, api_version=api.get("api_version"), api_documents=api.get("documents"),
              last_error=summary["error"], **({"last_success": now} if not summary["error"] else {}))
    db.commit()
    log(f"sync: seen {summary['seen']}, new {summary['new']}, changed {summary['changed']}, "
        f"text ok {summary['text_ok']}, failed {summary['text_failed']}")
    return summary


def status(db):
    counts = {r["status"]: r["n"] for r in db.execute("SELECT status, COUNT(*) AS n FROM ext_invoices GROUP BY status")}
    return {"documents": sum(counts.values()), "byStatus": counts, **get_state(db)}


# ---------------------------------------------------------------- background loop

wake = threading.Event()  # set to sync right now


def run_forever(db_path, client=None, interval=None):
    client = client or Client()
    interval = interval or int(os.environ.get("SPARKLOG_INVOICE_INTERVAL", "300"))
    while True:
        try:
            db = open_db(db_path)
            try:
                sync_once(db, client)
            finally:
                db.close()
        except Exception as e:  # keep the thread alive whatever happens
            log(f"sync failed: {type(e).__name__}: {e}")
        wake.wait(interval)
        wake.clear()


def start_background(db_path):
    t = threading.Thread(target=run_forever, args=(db_path,), daemon=True, name="invoice-sync")
    t.start()
    return t


def enabled():
    return bool(os.environ.get("SPARKLOG_INVOICE_API")) or os.path.exists(
        os.environ.get("SPARKLOG_INVOICE_KEY_FILE") or DEFAULT_KEY_FILE)


# ---------------------------------------------------------------- command line

def _db_path():
    main_db = os.environ.get("SPARKLOG_DB", "sparklog.db")
    return os.environ.get("SPARKLOG_INVOICES_DB") or os.path.join(os.path.dirname(os.path.abspath(main_db)), "invoices.db")


def main(argv):
    cmd = argv[1] if len(argv) > 1 else "check"
    client = Client()
    if cmd == "check":
        try:
            st = client.status()
            print(f"Connected to {client.base}: {st}")
            kinds = {}
            for item in client.manifest():
                key = (item.get("supplier") or "(unknown)", item.get("document_type") or "(none)")
                kinds[key] = kinds.get(key, 0) + 1
        except ApiError as e:
            print(f"FAILED: {e}")
            return 1
        print("\nDocuments by supplier and type:")
        for (sup, typ), n in sorted(kinds.items(), key=lambda kv: -kv[1]):
            print(f"  {n:4d}  {sup}  [{typ}]")
        return 0
    if cmd == "sync":
        db = open_db(_db_path())
        summary = sync_once(db, client)
        print(json.dumps(summary, indent=2))
        return 1 if summary["error"] else 0
    if cmd == "find":  # list documents whose text contains a word, to pick one for "show"
        db = open_db(_db_path())
        needle = " ".join(argv[2:]).strip()
        if not needle:
            print("Use: find TEXT")
            return 1
        rows = db.execute("SELECT ext_id, document_type, invoice_date, COALESCE(parse_status,'') ps FROM ext_invoices "
                          "WHERE text LIKE ? ESCAPE '\\' ORDER BY ext_id DESC LIMIT 30",
                          ("%" + needle.replace("%", "").replace("_", "\\_") + "%",)).fetchall()
        for r in rows:
            print(f"  #{r['ext_id']}  {r['document_type']}  {r['invoice_date'] or ''}  {r['ps']}")
        print(f"{len(rows)} shown (newest first).")
        return 0
    if cmd == "show":  # print one document's stored text, to look at a layout (it contains invoice details)
        db = open_db(_db_path())
        row = db.execute("SELECT supplier, document_type, text FROM ext_invoices WHERE ext_id = ?",
                         (int(argv[2]) if len(argv) > 2 and argv[2].isdigit() else -1,)).fetchone()
        if not row:
            print("No such document (use: show ID).")
            return 1
        print(f"# {row['supplier']} | {row['document_type']}")
        print(row["text"])
        return 0
    if cmd == "parse-report":
        db = open_db(_db_path())
        n = parse_pending(db, force=True)
        print(f"Read {n} documents with the current parsers.")
        nums = [a for a in argv[2:] if a.isdigit()]
        print(parse_report(db, int(nums[0]) if nums else 15, with_lines="--lines" in argv))
        return 0
    if cmd == "sample":
        out = argv[2] if len(argv) > 2 else "/tmp/invoice-samples.txt"
        n = int(argv[3]) if len(argv) > 3 else 4
        db = open_db(_db_path())
        rows = db.execute(
            "SELECT supplier, document_type, invoice_number, invoice_date, amount_ore, substr(text, 1, 6000) AS t "
            "FROM ext_invoices WHERE text IS NOT NULL AND text != '' GROUP BY supplier "
            "ORDER BY MAX(ext_id) DESC LIMIT ?", (n,)).fetchall()
        with open(out, "w", encoding="utf-8") as f:
            for r in rows:
                f.write(f"=== {r['supplier']} | {r['document_type']} | {r['invoice_number']} | {r['invoice_date']} | "
                        f"{r['amount_ore']}\n{r['t']}\n\n")
        os.chmod(out, 0o600)
        print(f"Wrote {len(rows)} sample(s) to {out}. They contain invoice text: look through them before sharing.")
        return 0
    print(__doc__)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv))
