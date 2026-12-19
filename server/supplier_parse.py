"""Reads supplier invoice text (from the accounting system's text extraction) into orders and lines.

One parser per supplier, written against real invoice layouts: Elektroskandia (Sonepar), Malmbergs,
Ahlsell and Hornbach. Anything a parser cannot read is reported as a warning, never guessed: no quantity,
price, discount or VAT is invented. Money is kept as integer öre; quantities and prices as exact decimals.

Each order carries the references the buyer wrote when ordering (the job number goes there), exactly as
printed, plus a job-number candidate. Reconciliation compares the sum of the lines against the invoice's own
totals so any difference stays visible.
"""
import re
from decimal import Decimal, ROUND_HALF_UP

PARSE_VERSION = 4

SUPPLIERS = ("Elektroskandia", "Malmbergs", "Ahlsell", "Hornbach", "KP Sverige", "Aprilice")
# only these document types may produce material costs; "unknown" only when the text itself says invoice
COST_TYPES = ("invoice", "credit", "unknown")


# ---------------------------------------------------------------- numbers

def num_eu(s):
    """'1 805,00' / '3.200,00' / '217,08-' -> Decimal."""
    s = s.strip()
    neg = s.startswith("-") or s.endswith("-")
    s = s.strip("-").replace(" ", "").replace("\u00a0", "").replace(".", "").replace(",", ".")
    d = Decimal(s)
    return -d if neg else d


def num_dot(s):
    """'1,234.50' / '137.00' / '-82.5%' -> Decimal."""
    s = s.strip().rstrip("%")
    neg = s.startswith("-") or s.endswith("-")
    s = s.strip("-").replace(" ", "").replace(",", "")
    d = Decimal(s)
    return -d if neg else d


def ore(d):
    return int((d * 100).to_integral_value(ROUND_HALF_UP))


def fmt(d):
    return format(d.normalize(), "f") if d == d.to_integral() else format(d, "f")


EU_AMOUNT = r"-?\d{1,3}(?:[ .]\d{3})+,\d{2}-?|-?\d+,\d{2}-?"


# ---------------------------------------------------------------- helpers

def nonblank_after(lines, idx):
    for j in range(idx + 1, len(lines)):
        if lines[j].strip():
            return j, lines[j]
    return None, None


def segments(line):
    return [p for p in re.split(r"\s{2,}", line.strip()) if p]


def find_line(lines, pattern, start=0):
    rx = re.compile(pattern)
    for i in range(start, len(lines)):
        if rx.search(lines[i]):
            return i
    return None


def job_candidate(ref):
    """(job number, 'exact' | 'embedded') from a reference string, or (None, None).
    'exact': the reference is just a job number (maybe with #, J or JOB in front)."""
    if not ref:
        return None, None
    s = ref.strip().upper()
    m = re.fullmatch(r"(?:#|JOB|J|ORDER|ARBETSORDER|ARB)?[\s:.\-]*(\d{4,6})", s)
    if m:
        return int(m.group(1)), "exact"
    m = re.search(r"(?<![\d.,])(\d{4,6})(?![\d.,])", s)
    if m:
        return int(m.group(1)), "embedded"
    return None, None


def new_order(order_no=None):
    return {"order_no": order_no, "refs": [], "lines": [], "order_net_ore": None, "extra_ore": 0, "warnings": []}


def add_ref(order, field, value):
    value = (value or "").strip()
    if value:
        order["refs"].append({"field": field, "value": value})


def make_line(order, **kw):
    kw.setdefault("e_number", None)
    kw.setdefault("unit", None)
    kw.setdefault("unit_price", None)
    kw.setdefault("discount", None)
    kw.setdefault("kind", "item")  # "charge" = freight and similar, not a product
    kw["line_no"] = len(order["lines"]) + 1
    order["lines"].append(kw)
    return kw


def reconcile(doc):
    """Compare the lines with the totals the invoice itself prints. Sets doc['status']."""
    orders = doc["orders"]
    total_lines = sum(l["net_ore"] for o in orders for l in o["lines"])
    extra = sum(o["extra_ore"] for o in orders)
    doc["lines_net_ore"] = total_lines
    if not any(o["lines"] for o in orders):
        doc["status"] = "no_lines"
        return
    problems = []
    for o in orders:
        if o["order_net_ore"] is not None:
            diff = o["order_net_ore"] - sum(l["net_ore"] for l in o["lines"]) - o["extra_ore"]
            if diff != 0:
                problems.append(f"order {o['order_no']}: lines differ from the order total by {diff / 100:.2f}")
    if doc.get("net_ore") is not None:
        diff = doc["net_ore"] - total_lines - extra
        # a rounding line (öresutjämning) never touches the net amount, so any difference is real
        if diff != 0:
            problems.append(f"invoice net differs from the lines by {diff / 100:.2f}")
    elif all(o["order_net_ore"] is None for o in orders):
        doc["status"] = "no_totals"
        return
    doc["warnings"].extend(problems)
    doc["status"] = "mismatch" if problems else "ok"


def blank_doc():
    return {"supplier": None, "invoice_number": None, "invoice_date": None, "net_ore": None, "vat_ore": None,
            "orders": [], "warnings": [], "status": "unparsed", "lines_net_ore": 0}


# ---------------------------------------------------------------- Elektroskandia (Sonepar)

ES_ENUM = r"E\s(?:[0-9A-Z]{2}\s\d{3}\s\d{2}|\d{7})"  # E-number: "E 20 442 14", "E MI 049 43" or "E 7464995"
ES_LINE = re.compile(
    r"^\s*(?P<qty>-?\d+(?:,\d+)?)\s+(?P<art>" + ES_ENUM + r"|\S+)\s+(?P<desc>.+?)\s+"
    r"(?P<price>" + EU_AMOUNT + r")(?:\s+(?P<rab>NTO|-?\d+(?:[.,]\d+)?))?\s+(?P<amt>" + EU_AMOUNT + r")\s*$")


def parse_elektroskandia(text):
    doc = blank_doc()
    doc["supplier"] = "Elektroskandia"
    m = re.search(r"Fakturadatum\s+(\d{6,})", text)
    pages = re.split(r"SAMMANDRAGS-FAKTURA", text)[1:]
    if not pages and re.search(r"KREDITNOTA|Antal\s+Artikelnr\s+Benämning", text):
        pages = [text]  # a credit note is one page that holds both the specification and the totals
        m = re.search(r"Fakturadatum\s+(\d{6,})", text) or re.search(r"Fakturanr/OCR[^\n]*\n\s*(\d{6,})", text)
    by_order = {}
    for page in pages:
        lines = page.split("\n")
        # invoice totals (first page)
        i = find_line(lines, r"Specifikationsnetto")
        if i is not None:
            _, vals = nonblank_after(lines, i)
            nums = re.findall(EU_AMOUNT, vals or "")
            if len(nums) >= 2:
                doc["net_ore"], doc["vat_ore"] = ore(num_eu(nums[0])), ore(num_eu(nums[1]))
        dm = re.search(r"(20\d\d-\d\d-\d\d)", page)
        if dm and not doc["invoice_date"]:
            doc["invoice_date"] = dm.group(1)
        if "SPECIFIKATION" not in page and not re.search(r"Antal\s+Artikelnr\s+Benämning", page):
            continue
        i = find_line(lines, r"Ordernr\s+Exp\.datum")
        order_no = None
        if i is not None:
            _, vals = nonblank_after(lines, i)
            mm = re.match(r"\s*(\d+)", vals or "")
            order_no = mm.group(1) if mm else None
        order = by_order.get(order_no)
        if order is None:
            order = new_order(order_no)
            by_order[order_no] = order
            doc["orders"].append(order)
        i = find_line(lines, r"Beställarens referens")
        if i is not None:
            _, vals = nonblank_after(lines, i)
            segs = segments(vals or "")
            if len(segs) >= 2:
                add_ref(order, "Beställarens referens", segs[-1])
            elif len(segs) == 1:
                add_ref(order, "Beställarens referens", segs[0])
                order["warnings"].append("reference line has one value; it may be the handler, not the reference")
        start = find_line(lines, r"Antal\s+Artikelnr\s+Benämning")
        if start is None:
            order["warnings"].append("no line table found on a specification page")
            continue
        prev = None
        for raw in lines[start + 1:]:
            if re.search(r"Moms\s+\d|Varunetto\s+Exp", raw):
                break
            if (not raw.strip() or re.match(r"\s*Lev\s+\d+", raw)
                    or re.match(r"\s*(URSPR LEVNR|I RAD FINNS|Retur\s|Avseende\s)", raw)):
                continue
            mm = ES_LINE.match(raw)
            if mm:
                art = mm.group("art")
                e_num = re.sub(r"\s", "", art)[1:] if re.fullmatch(ES_ENUM, art) else None
                price = num_eu(mm.group("price"))
                rab = Decimal(mm.group("rab").replace(",", ".")) if mm.group("rab") and mm.group("rab") != "NTO" else None  # NTO = net price
                prev = make_line(order, article=re.sub(r"\s", "", art), e_number=e_num, description=mm.group("desc").strip(),
                                 qty=fmt(num_eu(mm.group("qty"))), unit_price=fmt(price),
                                 discount=fmt(rab) if rab is not None else None, net_ore=ore(num_eu(mm.group("amt"))),
                                 raw=raw.strip())
            elif prev is not None and raw.startswith(" ") and not re.search(EU_AMOUNT + r"\s*$", raw):
                prev["description"] += " " + raw.strip()  # description continues on the next line
            else:
                order["warnings"].append("unreadable line: " + raw.strip()[:140])
        i = find_line(lines, r"Varunetto\s+Fakt\s+Exp\s+Frakt")
        if i is not None:  # credit note layout: goods net first, then VAT and the total
            _, vals = nonblank_after(lines, i)
            nums = re.findall(EU_AMOUNT, vals or "")
            if len(nums) >= 2:
                order["order_net_ore"] = doc["net_ore"] = ore(num_eu(nums[0]))
                doc["vat_ore"] = ore(num_eu(nums[1]))
        i = find_line(lines, r"Varunetto\s+Exp\s+Frakt")
        if i is not None:
            _, vals = nonblank_after(lines, i)
            nums = re.findall(EU_AMOUNT, vals or "")
            if nums:
                order["order_net_ore"] = ore(num_eu(nums[-1]))
                diff = order["order_net_ore"] - sum(l["net_ore"] for l in order["lines"])
                if len(nums) > 2 and diff:  # freight, packaging or distribution charge: its own line, allocated by hand
                    make_line(order, article=None, description="Freight, packaging or distribution charge", qty="1",
                              net_ore=diff, raw=vals.strip(), kind="charge")
    if m:
        doc["invoice_number"] = m.group(1)
    return doc


# ---------------------------------------------------------------- Malmbergs

MB_LINE = re.compile(
    r"^\s*(?P<row>\d+)\s+(?P<art>\S+)\s+(?:(?P<note>\d+)\s+)?(?P<date>\d\d-\d\d-\d\d)\s+(?P<qty>-?\d+(?:,\d+)?)\s+"
    r"(?P<unit>[A-ZÅÄÖ]{1,4})\s+(?P<price>" + EU_AMOUNT + r")(?:\s+(?P<rab>%|-?\d+(?:,\d+)?\s*%?))?\s+(?P<amt>" + EU_AMOUNT + r")\s*$")


MB_CHARGE = re.compile(r"^\s*(?P<label>[A-Za-zÅÄÖåäö][A-Za-zÅÄÖåäö .\-/]*?)\.{2,}\s+(?P<amt>" + EU_AMOUNT + r")\s*$")


def yymmdd_dashed(s):
    y, m, d = s.split("-")
    return f"20{y}-{m}-{d}"


def parse_malmbergs(text):
    doc = blank_doc()
    doc["supplier"] = "Malmbergs"
    lines = text.split("\n")
    m = re.search(r"Faktura nr\s+(\d+)", text)
    doc["invoice_number"] = m.group(1) if m else None
    m = re.search(r"Fakt\.datum\s+(\d\d-\d\d-\d\d)", text)
    doc["invoice_date"] = yymmdd_dashed(m.group(1)) if m else None
    order = new_order()
    doc["orders"].append(order)
    i = find_line(lines, r"Ert momsreg")
    if i is not None:
        _, vals = nonblank_after(lines, i)
        segs = segments(vals or "")
        if segs and re.fullmatch(r"SE\d{12}", segs[0]):
            segs = segs[1:]
        if segs and not re.fullmatch(r"[\d.,]+", segs[-1]) and len(segs) >= 2 and re.search(r"[a-zåäö]", segs[-1]):
            segs = segs[:-1]  # delivery terms ("Fritt vårt lager")
        if len(segs) >= 2:
            add_ref(order, "Ert ordernummer", segs[0])
            order["order_no"] = segs[1]
        elif len(segs) == 1:
            if job_candidate(segs[0])[1] == "exact" and not re.fullmatch(r"\d{7,}", segs[0]):
                add_ref(order, "Ert ordernummer", segs[0])
            else:
                order["order_no"] = segs[0]
    i = find_line(lines, r"Kundnummer\s+Godsmärke")
    if i is not None:
        _, vals = nonblank_after(lines, i)
        segs = segments(vals or "")
        dates = [k for k, s in enumerate(segs) if re.fullmatch(r"\d\d-\d\d-\d\d", s)]
        if len(segs) >= 3 and dates and dates[0] >= 2:
            add_ref(order, "Godsmärke", segs[1])
    start = find_line(lines, r"Rad\s+Artikel\s+Följesedel")
    prev = None
    if start is None:
        order["warnings"].append("no line table found")
    if start is not None:
        for raw in lines[start + 1:]:
            if re.search(r"Ordertotal", raw):
                nums = re.findall(EU_AMOUNT, raw)
                if nums:
                    order["order_net_ore"] = ore(num_eu(nums[-1]))
                break
            if not raw.strip() or re.match(r"\s*Pris\s*$", raw):
                continue
            cm = MB_CHARGE.match(raw)
            if cm:  # "Frakt......   99,00"
                make_line(order, article=None, description=cm.group("label").strip(" ."), qty="1",
                          net_ore=ore(num_eu(cm.group("amt"))), raw=raw.strip(), kind="charge")
                prev = None
                continue
            mm = MB_LINE.match(raw)
            if mm:
                price = num_eu(mm.group("price"))
                rab = mm.group("rab")
                rabd = None
                if rab and re.search(r"\d", rab):
                    rabd = Decimal(rab.replace("%", "").strip().replace(",", "."))
                prev = make_line(order, article=mm.group("art"), description="", qty=fmt(num_eu(mm.group("qty"))),
                                 unit=mm.group("unit"), unit_price=fmt(price), discount=fmt(rabd) if rabd is not None else None,
                                 net_ore=ore(num_eu(mm.group("amt"))), raw=raw.strip())
                if mm.group("note"):
                    prev["delivery_note"] = mm.group("note")
            elif prev is not None and not re.search(EU_AMOUNT + r"\s*$", raw):
                prev["description"] = (prev["description"] + " " + raw.strip()).strip()
            else:
                order["warnings"].append("unreadable line: " + raw.strip()[:140])
    i = find_line(lines, r"Summa före moms")
    if i is not None:
        _, vals = nonblank_after(lines, i)
        nums = re.findall(EU_AMOUNT, vals or "")
        if len(nums) >= 2:
            doc["net_ore"], doc["vat_ore"] = ore(num_eu(nums[0])), ore(num_eu(nums[1]))
    return doc


# ---------------------------------------------------------------- Ahlsell

AH_NUM = r"-?\d{1,3}(?:[ ,]\d{3})*\.\d{2}|-?\d+\.\d{2}"  # 1 175.00 / 137.00
AH_LINE = re.compile(
    r"^\s*(?P<pos>\d+)\s+(?P<art>\S+)\s+(?P<date>\d{6})\s+(?P<qty>-?[\d.,]+)\s+(?P<unit>[A-ZÅÄÖa-zåäö]{1,4})\s+"
    r"(?P<price>" + AH_NUM + r")(?:\s+(?P<rab>-?[\d.,]+\s*%|NETTO))?\s+(?P<amt>" + AH_NUM + r")\s*$")


def parse_ahlsell(text):
    doc = blank_doc()
    doc["supplier"] = "Ahlsell"
    lines = text.split("\n")
    order = new_order()
    doc["orders"].append(order)
    i = find_line(lines, r"Best\. datum\s+Ordernummer")
    if i is not None:
        _, vals = nonblank_after(lines, i)
        nums = re.findall(r"\d+", vals or "")
        if len(nums) >= 3:
            order["order_no"], doc["invoice_number"] = nums[1], nums[2]
            d = nums[0]
            doc["invoice_date"] = f"20{d[:2]}-{d[2:4]}-{d[4:6]}" if len(d) == 6 else None
    i = find_line(lines, r"Godsmärke\s+Betalningsvillkor")
    if i is not None:
        _, vals = nonblank_after(lines, i)
        segs = segments(vals or "")
        pay = next((k for k, s in enumerate(segs) if re.search(r"\d+\s*Dagar|Kontant|netto", s, re.I)), None)
        if pay is not None:
            add_ref(order, "Godsmärke", " ".join(segs[:pay]))
            rest = segs[pay + 1:]
            if rest:
                add_ref(order, "Kund IO", rest[0])
            if len(rest) > 1:
                add_ref(order, "Objektnummer", rest[1])
    start = find_line(lines, r"Pos\s+Beskrivning")
    prev = None
    if start is None:
        order["warnings"].append("no line table found")
    if start is not None:
        for k in range(start + 2, len(lines)):
            raw = lines[k]
            if re.match(r"\s*Moms\s", raw) or re.search(r"Skanna med din bankapp", raw):
                break
            if not raw.strip():
                continue
            mm = AH_LINE.match(raw)
            if mm:
                rab = mm.group("rab")
                rabd = abs(num_dot(rab)) if rab and rab != "NETTO" else None  # printed as -82.5%; NETTO = net price
                prev = make_line(order, article=mm.group("art"), description="", qty=fmt(num_dot(mm.group("qty"))),
                                 unit=mm.group("unit"), unit_price=fmt(num_dot(mm.group("price"))),
                                 discount=fmt(rabd) if rabd is not None else None,
                                 net_ore=ore(num_dot(mm.group("amt"))), raw=raw.strip())
            elif prev is not None and not prev["description"]:
                prev["description"] = segments(raw)[0]  # the rest of the row is the not-yet-delivered quantity
            elif re.match(r"\s*\(\*\d+\)", raw):
                continue
            elif prev is not None and not re.search(r"[.,]\d{2}\s*$", raw):
                prev["description"] = (prev["description"] + " " + raw.strip())[:200]  # description runs over more lines
            else:
                # an amount we cannot place (freight, fee, credit...): never swallowed, reported instead
                order["warnings"].append("unreadable line: " + raw.strip()[:140])
    for i, ln in enumerate(lines):
        if not re.search(r"Belopp exkl moms\s+Momsbelopp", ln):
            continue
        _, vals = nonblank_after(lines, i)
        nums = re.findall(r"-?\d[\d,]*\.\d{2}", re.sub(r"(\d) (\d{3}\.)", r"\1\2", vals or ""))
        if len(nums) >= 2:  # the first page prints this row empty; the last page has the amounts
            doc["net_ore"], doc["vat_ore"] = ore(num_dot(nums[-2])), ore(num_dot(nums[-1]))
    if doc["net_ore"] is None:
        doc["warnings"].append("no totals found")
    return doc


# ---------------------------------------------------------------- Hornbach

HB_LINE = re.compile(
    r"^\s*(?P<pos>\d+)\s+(?P<art>\d{5,9})\s+(?P<desc>.+?)\s+(?P<qty>-?\d+(?:,\d+)?)\s+(?P<unit>[A-ZÅÄÖ]{1,4})\s+"
    r"(?P<price>" + EU_AMOUNT + r")\s+(?P<amt>" + EU_AMOUNT + r")\s+(?P<vatpct>\d+,\d+)%\s+(?P<vat>" + EU_AMOUNT + r")\s*$")


def parse_hornbach(text):
    doc = blank_doc()
    doc["supplier"] = "Hornbach"
    lines = text.split("\n")
    m = re.search(r"Faktura Nr\.:\s*(\S+)", text)
    doc["invoice_number"] = m.group(1) if m else None
    m = re.search(r"Fakturadatum:\s*(\d\d)\.(\d\d)\.(\d{4})", text)
    doc["invoice_date"] = f"{m.group(3)}-{m.group(2)}-{m.group(1)}" if m else None
    order = None
    prev = None
    for raw in lines:
        km = re.search(r"Kassadok\.-Nr\.:\s*(\S+)|FS nr\./datum:\s*(\S+)", raw)
        if km:
            order = new_order((km.group(1) or km.group(2)).split("/")[0])  # one section per receipt; Hornbach prints no customer reference
            doc["orders"].append(order)
            prev = None
            continue
        if order is None:
            continue
        if re.match(r"\s*Totalt följesedel", raw):
            nums = re.findall(EU_AMOUNT, raw)
            if nums:
                order["order_net_ore"] = ore(num_eu(nums[-1]))
            prev = None
            continue
        mm = HB_LINE.match(raw)
        if mm:
            prev = make_line(order, article=mm.group("art"), description=mm.group("desc").strip(),
                             qty=fmt(num_eu(mm.group("qty"))), unit=mm.group("unit"), unit_price=fmt(num_eu(mm.group("price"))),
                             net_ore=ore(num_eu(mm.group("amt"))), raw=raw.strip())
        elif prev is not None and raw.strip() and raw.startswith(" ") and not re.search(EU_AMOUNT + r"\s*$", raw):
            prev["description"] += " " + raw.strip()
    if not any(o["lines"] for o in doc["orders"]):
        doc["warnings"].append("no receipt sections or lines found")
    m = re.search(r"Fakturabelopp\s+(" + EU_AMOUNT + r")\s+--\s+(" + EU_AMOUNT + r")", text)
    if m:
        doc["net_ore"], doc["vat_ore"] = ore(num_eu(m.group(1))), ore(num_eu(m.group(2)))
    return doc


# ---------------------------------------------------------------- KP Sverige

KP_LINE = re.compile(
    r"^\s*(?P<art>\d{4,8})\s+(?P<desc>.+?)\s+(?P<qty>\d+(?:,\d+)?)\s+(?P<price>" + EU_AMOUNT + r")\s+(?P<amt>" + EU_AMOUNT + r")\s*$")
CHARGE_WORDS = re.compile(r"^\s*(frakt|fraktkostnad|utökad kredittid|faktureringsavgift|fakturaavgift|aviavgift|emballage|expeditionsavgift)\b", re.I)


def parse_kp(text):
    doc = blank_doc()
    doc["supplier"] = "KP Sverige"
    lines = text.split("\n")
    m = re.search(r"^\s*FAKTURA\s+(\d{6,})", text, re.M)
    doc["invoice_number"] = m.group(1) if m else None
    m = re.search(r"Fakturadatum\s+(\d{4}-\d\d-\d\d)", text)
    doc["invoice_date"] = m.group(1) if m else None
    order = new_order()  # KP prints no buyer reference or order number on the invoice
    doc["orders"].append(order)
    start = find_line(lines, r"^\s*Artikel\s+Antal\s+á-pris\s+Total")
    if start is None:
        doc["warnings"].append("no line table found")
        return doc
    prev = None
    for raw in lines[start + 1:]:
        if re.match(r"\s*Moms\s+\d", raw):
            mm = re.search(r"av\s+(" + EU_AMOUNT + r")\s+(" + EU_AMOUNT + r")\s*$", raw)
            if mm:
                doc["net_ore"], doc["vat_ore"] = ore(num_eu(mm.group(1))), ore(num_eu(mm.group(2)))
            break
        if not raw.strip():
            continue
        mm = KP_LINE.match(raw)
        if mm:
            kind = "charge" if CHARGE_WORDS.match(mm.group("desc")) else "item"
            prev = make_line(order, article=mm.group("art"), description=mm.group("desc").strip(),
                             qty=fmt(num_eu(mm.group("qty"))), unit_price=fmt(num_eu(mm.group("price"))),
                             net_ore=ore(num_eu(mm.group("amt"))), raw=raw.strip(), kind=kind)
        elif prev is not None and raw.startswith(" ") and not re.search(EU_AMOUNT + r"\s*$", raw):
            prev["description"] += " " + raw.strip()
            if prev["kind"] == "item" and CHARGE_WORDS.match(prev["description"]):
                prev["kind"] = "charge"
        else:
            order["warnings"].append("unreadable line: " + raw.strip()[:140])
    return doc


# ---------------------------------------------------------------- Aprilice

AP_NUM = r"-?\d{1,3}(?:,\d{3})*\.\d{2}|-?\d+\.\d{2}"
AP_LINE = re.compile(
    r"^\s*(?P<art>\S.*?)\s{2,}(?P<desc>\S.*?)\s+(?P<qty>\d[\d,]*\.\d{2})\s+(?P<unit>[A-ZÅÄÖ]{2,8})\s+(?P<price>" + AP_NUM +
    r")\s+(?P<order>\d{5,})(?:\s+(?P<rab>-?[\d.,]+%))?\s+(?P<amt>" + AP_NUM + r")\s*$")
AP_SERIAL = re.compile(r"^\s*[0-9A-Z]{6,}\s+\d+\.\d{2}\s*$|^\s*Parti-/serienr\.")


def parse_aprilice(text):
    doc = blank_doc()
    doc["supplier"] = "Aprilice"
    lines = text.split("\n")
    m = re.search(r"Fakturanr:\s*(\d+)", text)
    doc["invoice_number"] = m.group(1) if m else None
    m = re.search(r"Fakturadatum:\s*(\d{4}-\d\d-\d\d)", text)
    doc["invoice_date"] = m.group(1) if m else None
    ext = None
    m = re.search(r"Extern referens:\s*(.+)", text)
    if m:
        ext = segments(m.group(1))[0]
    by_order = {}
    in_table = False
    prev = None
    seen_header = False
    for raw in lines:
        if re.search(r"Art\.nr\s+Beskrivning\s+Antal\s+Enhet", raw):
            in_table, seen_header, prev = True, True, None
            continue
        if re.match(r"\s*(Aprilice AB|Momsspec)", raw):
            in_table, prev = False, None
            continue
        if not in_table or not raw.strip():
            continue
        if AP_SERIAL.match(raw):
            prev = None
            continue
        mm = AP_LINE.match(raw)
        if mm:
            no = mm.group("order")
            order = by_order.get(no)
            if order is None:
                order = new_order(no)
                add_ref(order, "Extern referens", ext)
                by_order[no] = order
                doc["orders"].append(order)
            kind = "charge" if re.match(r"\s*(FRAKT|FREIGHT)\b", mm.group("art"), re.I) else "item"
            prev = make_line(order, article=mm.group("art").strip(), description=mm.group("desc").strip(),
                             qty=fmt(num_dot(mm.group("qty"))), unit=mm.group("unit"),
                             unit_price=fmt(num_dot(mm.group("price"))), net_ore=ore(num_dot(mm.group("amt"))),
                             discount=(fmt(abs(num_dot(mm.group("rab")))) if mm.group("rab") else None),
                             raw=raw.strip(), kind=kind)
        elif prev is not None and raw.startswith(" ") and not re.search(r"\d\.\d{2}\s*$", raw):
            prev["description"] += " " + raw.strip()
        else:
            if not by_order:
                by_order[None] = new_order()
                doc["orders"].append(by_order[None])
            next(iter(by_order.values()))["warnings"].append("unreadable line: " + raw.strip()[:140])
    if not seen_header:
        doc["warnings"].append("no line table found")
    m = re.search(r"Belopp exkl\. moms\s+(" + AP_NUM + r")", text)
    if m:
        doc["net_ore"] = ore(num_dot(m.group(1)))
    m = re.search(r"Total moms\s+(" + AP_NUM + r")", text)
    if m:
        doc["vat_ore"] = ore(num_dot(m.group(1)))
    return doc


PARSERS = {"Elektroskandia": parse_elektroskandia, "Malmbergs": parse_malmbergs,
           "Ahlsell": parse_ahlsell, "Hornbach": parse_hornbach,
           "KP Sverige": parse_kp, "Aprilice": parse_aprilice}

# how an invoice from each supplier announces itself, used when the accounting system could not name the supplier
SIGNATURES = (
    ("Elektroskandia", r"SAMMANDRAGS-FAKTURA|Sonepar|Elektroskandia"),
    ("Malmbergs", r"Malmbergs Elektriska"),
    ("Ahlsell", r"Ahlsell Sverige"),
    ("Hornbach", r"HORNBACH"),
    ("KP Sverige", r"KP Sverige AB"),
    ("Aprilice", r"Aprilice AB"),
)
INVOICE_MARKERS = {
    "Elektroskandia": r"SAMMANDRAGS-FAKTURA",
    "Malmbergs": r"Faktura nr\s+\d",
    "Ahlsell": r"^\s*(?:KREDIT)?FAKTURA\b",
    "Hornbach": r"Faktura Nr\.",
    "KP Sverige": r"^\s*FAKTURA\s+\d{6,}",
    "Aprilice": r"^\s*FAKTURA\s*$",
}


def detect_supplier(meta_supplier, text):
    if meta_supplier in PARSERS:
        return meta_supplier
    for name, pat in SIGNATURES:
        if re.search(pat, text or "", re.I if name != "Elektroskandia" else 0):
            return name
    return meta_supplier


def flip_credit(doc, doc_type, text):
    """A credit note that prints its amounts without a minus sign must reduce the costs: make them negative."""
    if doc_type != "credit" and not re.search(r"KREDITNOTA|KREDITFAKTURA", text):
        return
    lines = [l for o in doc["orders"] for l in o["lines"]]
    if not lines or any(l["net_ore"] < 0 for l in lines) or sum(l["net_ore"] for l in lines) <= 0:
        return  # already signed (or nothing to flip)
    for l in lines:
        l["net_ore"] = -l["net_ore"]
    for o in doc["orders"]:
        if o["order_net_ore"] is not None:
            o["order_net_ore"] = -o["order_net_ore"]
        o["extra_ore"] = -o["extra_ore"]
    for k in ("net_ore", "vat_ore"):
        if doc[k] is not None:
            doc[k] = -doc[k]


def parse_document(meta_supplier, doc_type, text):
    """Returns a parsed document dict. doc['status'] is one of: ok, mismatch, no_totals, no_lines,
    skipped_type (a reminder, statement, order confirmation... never a cost), skipped_supplier (not a material
    supplier), skipped_unknown (unclassified and does not read as an invoice), error."""
    supplier = detect_supplier(meta_supplier, text)
    doc = blank_doc()
    doc["supplier"] = supplier
    if supplier not in PARSERS:
        doc["status"] = "skipped_supplier"
        return doc
    if (doc_type or "unknown") not in COST_TYPES:
        doc["status"] = "skipped_type"
        return doc
    if re.search(r"PÅMINNELSE|KONTOUTDRAG|BETALNINGSPÅMINNELSE", "\n".join((text or "").split("\n")[:12]), re.I):
        doc["status"] = "skipped_type"  # payment reminder or statement: lists invoices, is not one
        return doc
    if (doc_type or "unknown") == "unknown" and not re.search(INVOICE_MARKERS[supplier], text or "", re.M):
        doc["status"] = "skipped_unknown"
        return doc
    try:
        doc = PARSERS[supplier](text or "")
    except Exception as e:  # a layout we did not expect must never break the sync
        doc["status"] = "error"
        doc["warnings"].append(f"parser error: {type(e).__name__}")
        return doc
    for o in doc["orders"]:
        o["job_candidates"] = []
        for r in o["refs"]:
            job, kind = job_candidate(r["value"])
            r["job"], r["kind"] = job, kind
            if job:
                o["job_candidates"].append({"job": job, "kind": kind, "field": r["field"]})
        doc["warnings"].extend(o["warnings"])
    flip_credit(doc, doc_type, text or "")
    reconcile(doc)
    return doc
