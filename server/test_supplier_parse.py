"""Tests for the supplier invoice parsers. The fixtures are invented but follow the layouts of real
invoices from each supplier (no real customer data is kept in the repository)."""
import os
import sys
import tempfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import bokforing
import supplier_parse as sp

ES_HEAD = """                       SAMMANDRAGS-FAKTURA       Anges vid betalning!        Sida      {p}
                                                                      Fakturanr/OCR       Sidantal      3
                                     Fakturadatum                        57000001
Se-191 83 SOLLENTUNA            2026-10-22
"""
ES_PAGE1 = ES_HEAD.format(p=1) + """
 Kundnr   Objekt              Ordernr             Leverans(er)
 10001   GRUNDOBJ        1000001           01
 10001   GRUNDOBJ        1000002           01

                                     Moms 25.00 % beräknad på ( 1000.00    )  250.00
 Specifikationsnetto  Fakt                              Moms         Öresutj     Summa
          1 000,00                                                   250,00          0,00         1 250,00
"""
ES_ORDER = ES_HEAD.format(p="{p}") + """                          SPECIFIKATION
    Er handläggare                                             Beställarens referens
   KALLE                                 {ref}
    Ordernr           Exp.datum         Period
   {order}          2026-10-22       202610
    Kundnr            Objekt
   10001         GRUNDOBJ

    Antal      Artikelnr         Benämning                         Pris            Rab    Belopp
                                Lev 01 001 Exp 2026-10-22
{lines}
                          Moms 25.00 % beräknad på                       {net}              {vat}

    Varunetto             Exp  Frakt       Emb           Distravg                 Belopp exkl moms betalas ej
{totals}
"""


def es_doc(order2_totals="               400,00                                                                                   400,00"):
    o1 = ES_ORDER.format(
        p=2, ref="1042", order="1000001", net="600,00", vat="150,00",
        lines="            3 E 10 000 01        TESTPRODUKT KNIVS                          1 000,00 80.00                      600,00",
        totals="               600,00                                                                                   600,00")
    o2 = ES_ORDER.format(
        p=3, ref="TESTKUND 1043", order="1000002", net="400,00", vat="100,00",
        lines="            1 E 10 000 02       TESTPRODUKT JORDF                  400,00                              400,00\n"
              "                                  ELEKTRISK ENHET",
        totals=order2_totals)
    return ES_PAGE1 + o1 + o2


MB = """                                      Faktura
                                                                                                                        SIDA    1(1)
                                                                             Faktura nr        4000001               Fakt.datum     26-10-22
       Ert momsreg.nr.                      Ert ordernummer                 Ordernummer                                Leveransvillkor
      SE000000000001           1044                    5000001                                             Fritt vårt lager

      Kundnummer                   Godsmärke                      Orderdatum                                     Betaln.villkor
      10002                                                         26-10-22                            30 Dagar netto

    Rad   Artikel                                                     Följesedel    Avs.dat       Kvantitet    Enh            Brutto         Rabatt            Belopp
                                                                                                                                         Pris
      10  3000001                                  5000002    26-10-22       1    ST        3.200,00       %      3.200,00
        TESTPRODUKT UTTAG
      20  3000002                                  5000002    26-10-22       2    M         1.234,50       10,00 %      2.222,10
        TESTKABEL 5G16
                                                                  Ordertotal                                                              5.422,10
       Summa före moms Summa moms            Öresutjämning       Totala justeringar                                  Fakt.belopp förf.
                   5.422,10      1.355,53                                                           SEK    6.777,63
            Postadress                                 Bankgiro 000-0000
      Malmbergs Elektriska AB (publ)                  IBAN
"""

AH = """                        FAKTURA                                          Sida 1
                                                         Best. datum      Ordernummer     Fakturanummer (anges vid betalning)
                                           261019       50000001     8521000001
      Godsmärke                         Betalningsvillkor               Kund IO                        Objektnummer
      1045                      30 Dagar                       Kunden AB

   Pos   Beskrivning                     Leveransdatum Levererad kvantitet    Enhet     Grundpris          Rabatt/Tillägg     Summa, netto
          Artikelnummer                                     Restnot. kvantitet
     1  4000001                  261019               2.00   M             137.00  -82.5%                   47.95
        TESTKABEL N 7G0.75                              0.00
           (*5)
     2  4000002                  261019               1.00   ST            1,200.50                         1,200.50
        KOPPLINGSDOSA

       Moms                                                    25%                            312.11
 Summa                     Öresutjämning                           Belopp exkl moms              Momsbelopp            Moms%
                         0.06                                         1,248.45                   312.11
"""

HB = """HORNBACH Byggmarknad AB, Varuhus: Helsingborg
                                                                 Fakturadatum:          11.10.2026
Faktura Nr.: KOR0600000001
 Kassadok.-Nr.: 900000000000001/11.10.2026  Varuhus: Helsingborg  Mottagare: Test Person  Lev. sätt: Hämtas
    1    9000001  Testdimmer LED          1 ST          439,20        439,20   25,00%    109,80
    2    9000002 LAMPUTTAG DCL 1-v, jordat, inf., takdosa med     2 ST           93,60         187,20   25,00%      46,80
                         mittstolpe, vit
 Totalt följesedel                                                                               626,40
 Kassadok.-Nr.: 900000000000002/12.10.2026  Varuhus: Helsingborg  Mottagare: Test Person  Lev. sätt: Hämtas
    1    9000003  STRÖMBRYTARE 1-pol/trapp                        1 ST           50,40         50,40   25,00%      12,60
 Totalt följesedel                                                                                50,40
 Fakturabelopp                     676,80                                --                         169,20               846,00
"""


def main():
    # ---- Elektroskandia: two orders, references, discount, reconciliation
    d = sp.parse_document("Elektroskandia", "invoice", es_doc())
    assert d["status"] == "ok", d["warnings"]
    assert d["invoice_number"] == "57000001" and d["invoice_date"] == "2026-10-22"
    assert d["net_ore"] == 100000 and d["vat_ore"] == 25000
    o1, o2 = d["orders"]
    assert o1["order_no"] == "1000001" and o1["refs"][0]["value"] == "1042"
    assert o1["job_candidates"] == [{"job": 1042, "kind": "exact", "field": "Beställarens referens"}]
    assert o2["job_candidates"][0] == {"job": 1043, "kind": "embedded", "field": "Beställarens referens"}
    l1 = o1["lines"][0]
    assert (l1["article"], l1["e_number"], l1["qty"], l1["unit_price"], l1["discount"], l1["net_ore"]) == \
        ("E1000001", "1000001", "3", "1000", "80", 60000)
    assert o2["lines"][0]["description"] == "TESTPRODUKT JORDF ELEKTRISK ENHET"  # description continues
    assert o2["lines"][0]["discount"] is None

    # freight on an order: its own line of kind 'charge', not hidden in a product line
    d = sp.parse_document("Elektroskandia", "invoice",
                          es_doc("               400,00                          50,00                                                   450,00"))
    ch = [l for l in d["orders"][1]["lines"] if l["kind"] == "charge"]
    assert len(ch) == 1 and ch[0]["net_ore"] == 5000 and d["orders"][1]["order_net_ore"] == 45000
    assert d["status"] == "mismatch"  # the invoice net (1000) no longer equals lines + extra (1050): visible, not hidden

    # a missing line shows up as a mismatch
    d = sp.parse_document("Elektroskandia", "invoice", es_doc().replace("400,00                              400,00\n", ""))
    assert d["status"] != "ok"

    # ---- Malmbergs: dot thousands, two lines, discount percent, reference + supplier order number
    d = sp.parse_document("Malmbergs", "invoice", MB)
    assert d["status"] == "ok", d["warnings"]
    assert d["invoice_number"] == "4000001" and d["invoice_date"] == "2026-10-22"
    assert d["net_ore"] == 542210 and d["vat_ore"] == 135553
    o = d["orders"][0]
    assert o["order_no"] == "5000001" and o["refs"] == [{"field": "Ert ordernummer", "value": "1044", "job": 1044, "kind": "exact"}]
    assert [(l["article"], l["qty"], l["unit"], l["discount"], l["net_ore"]) for l in o["lines"]] == \
        [("3000001", "1", "ST", None, 320000), ("3000002", "2", "M", "10", 222210)]
    assert o["lines"][1]["description"] == "TESTKABEL 5G16"

    # ---- Ahlsell: dot decimals, thousands commas, negative discount printed as -82.5%
    d = sp.parse_document("Ahlsell", "invoice", AH)
    assert d["status"] == "ok", d["warnings"]
    assert d["invoice_number"] == "8521000001" and d["invoice_date"] == "2026-10-19"
    o = d["orders"][0]
    assert o["order_no"] == "50000001" and o["refs"][0]["job"] == 1045
    assert [(l["article"], l["qty"], l["discount"], l["net_ore"], l["description"]) for l in o["lines"]] == \
        [("4000001", "2", "82.5", 4795, "TESTKABEL N 7G0.75"), ("4000002", "1", None, 120050, "KOPPLINGSDOSA")]
    assert d["net_ore"] == 124845

    # ---- Hornbach: one section per receipt, no reference, wrapped descriptions
    d = sp.parse_document("Hornbach", "invoice", HB)
    assert d["status"] == "ok", d["warnings"]
    assert d["invoice_number"] == "KOR0600000001" and d["invoice_date"] == "2026-10-11"
    assert [o["order_no"] for o in d["orders"]] == ["900000000000001", "900000000000002"]
    assert all(o["refs"] == [] for o in d["orders"])
    assert d["orders"][0]["lines"][1]["description"].endswith("mittstolpe, vit")
    assert d["net_ore"] == 67680 and d["lines_net_ore"] == 67680

    # ---- classification: reminders etc. never become costs; unknown only when it reads as an invoice
    assert sp.parse_document("Elektroskandia", "reminder", es_doc())["status"] == "skipped_type"
    assert sp.parse_document("Malmbergs", "order", MB)["status"] == "skipped_type"
    assert sp.parse_document("Elektroskandia", "unknown", "Följesedel 123\nnågot annat")["status"] == "skipped_unknown"
    assert sp.parse_document("Elektroskandia", "unknown", es_doc())["status"] == "ok"
    assert sp.parse_document("Hallon", "invoice", "abonnemang")["status"] == "skipped_supplier"
    assert sp.parse_document("CapitalBox", "invoice", "lån")["status"] == "skipped_supplier"
    # supplier recognised from the text when the accounting system could not name it
    assert sp.parse_document(None, "invoice", MB)["supplier"] == "Malmbergs"
    assert sp.parse_document(None, "unknown", es_doc())["status"] == "ok"
    # garbage never crashes the sync
    assert sp.parse_document("Ahlsell", "invoice", "%%% nothing %%%")["status"] in ("no_lines", "error")

    # ---- job number candidates
    jc = sp.job_candidate
    assert jc("1042") == (1042, "exact") and jc("#1042") == (1042, "exact") and jc("Job 1042") == (1042, "exact")
    assert jc("TESTKUND") == (None, None) and jc("TESTKUND 1042") == (1042, "embedded")
    assert jc("3.200,00") == (None, None) and jc("12") == (None, None)
    assert sp.num_eu("217,08-") == -sp.num_eu("217,08") and sp.num_dot("-82.5%") == sp.num_dot("-82.5")

    # ---- stored by the sync, idempotent, re-read when the text changes
    tmp = tempfile.mkdtemp()
    db = bokforing.open_db(os.path.join(tmp, "i.db"))
    db.execute("INSERT INTO ext_invoices (ext_id, supplier, document_type, text, text_fetched_at, first_seen, last_seen, updated_at) "
               "VALUES (1, 'Malmbergs', 'invoice', ?, 100, 1, 1, 1)", (MB,))
    assert bokforing.parse_pending(db, now=200) == 1
    assert bokforing.parse_pending(db, now=201) == 0  # nothing new
    st = db.execute("SELECT parse_status, net_ore, lines_net_ore FROM ext_invoices").fetchone()
    assert tuple(st) == ("ok", 542210, 542210)
    assert db.execute("SELECT COUNT(*) FROM ext_lines").fetchone()[0] == 2
    db.execute("UPDATE ext_invoices SET text = ?, text_fetched_at = 300", (MB.replace("5.422,10", "5.422,11"),))
    assert bokforing.parse_pending(db, now=400) == 1
    assert db.execute("SELECT COUNT(*) FROM ext_lines").fetchone()[0] == 2  # replaced, not duplicated
    assert db.execute("SELECT parse_status FROM ext_invoices").fetchone()[0] == "mismatch"
    db.execute("UPDATE ext_invoices SET parse_warnings = ?", ('["unreadable line: 1 FRAKT 950,00", "order 1: lines differ"]',))
    plain = bokforing.parse_report(db, 5)
    assert "FRAKT" not in plain and "unreadable line" in plain
    assert "FRAKT 950,00" in bokforing.parse_report(db, 5, with_lines=True)
    assert bokforing.fingerprint("\n   \nSAMMANDRAGS-FAKTURA   Sida 12\n") == "SAMMANDRAGS-FAKTURA Sida #"
    report = bokforing.parse_report(db, 5)
    assert "Malmbergs" in report and "mismatch" in report and "exact job number" in report
    assert "TESTPRODUKT" not in report  # the report never contains invoice text

    print("all supplier parser tests passed")


if __name__ == "__main__":
    main()

def test_net_price_and_charge_lines():
    """NTO / NETTO (net price, no discount), letter E-numbers, spaced thousands and freight rows (synthetic)."""
    m = sp.ES_LINE.match("1 E MI 000 01       TESTPRODUKT EN                    123,00 NTO                        123,00")
    assert m and m["rab"] == "NTO" and m["art"] == "E MI 000 01"
    m = sp.AH_LINE.match("1  1234567                  260101               1.00   ST          1 234.00 NETTO              1 234.00")
    assert m and m["rab"] == "NETTO" and m["price"] == "1 234.00"
    m = sp.MB_CHARGE.match("Frakt.........................                                                      77,00")
    assert m and m["label"] == "Frakt"
    print("ok test_net_price_and_charge_lines")


test_net_price_and_charge_lines()

ES_CREDIT = """                                                       Anges vid betalning!        Sida 1
                                                                Fakturanr/OCR            Sidantal 1
                                                            50000001
Sonepar Sverige AB          KREDITNOTA
S-191 83 SOLLENTUNA             Fakturadatum
                                     2026-01-08
Er handläggare                                                  Beställarens referens
TEST PERSON                          1042
Ordernr        Exp.datum              Period                  Betalningsvillkor
9000001        2026-01-07           202601
Antal      Artikelnr        Benämning                                  Pris i SEK Rab               Belopp i SEK
                   URSPR LEVNR: 1234567 01
                                                I RAD FINNS
                           Retur 01 117 Exp 26-01-07
                        Avseende Faktnr 50000000
       6 E 1234567      TESTLAMPA 12V VIT 2700K                 111,00 NTO                   666,00
                    Moms 25.00 % beräknad på              666,00                         166,50

Varunetto         Fakt  Exp    Frakt      Emb         Distr.avg   Moms       Öresutj Summa i SEK
          666,00                                                       166,50   -0,50            832,00
"""

AH_TWO_PAGE = """                        FAKTURA                                          Sida 1
      Godsmärke                         Betalningsvillkor               Kund IO                        Objektnummer
      Lager                        30 Dagar                       Lager
   Pos   Beskrivning                     Leveransdatum Levererad kvantitet    Enhet     Grundpris          Rabatt/Tillägg     Summa, netto
          Artikelnummer                                     Restnot. kvantitet
     1  1000001                  260101               1.00   ST            500.00  -50.0%                 250.00
       TESTPRODUKT A                                  0.00                       -10%
      TEST TILLVERKARE

     2  1000002                  260101               2.00   ST          1 000.00 NETTO              2 000.00
       TESTPRODUKT B                                  0.00
        X1

 Summa                     Öresutjämning                           Belopp exkl moms              Momsbelopp            Moms%

                        FAKTURA                                          Sida 2
 Summa                     Öresutjämning                           Belopp exkl moms              Momsbelopp            Moms%
                          -0.23                                  2 250.00                 562.50
"""

HB_FS = """HORNBACH Byggmarknad AB, Varuhus: Test
Fakturadatum:          05.07.2026
Faktura Nr.: KOR0000000001
   Pos    Art.nr     Benämning                                         Antal/         Enh.pris        Belopp  Moms %    Moms
FS nr./datum: 70000001/02.07.2026  Varuhus: Test  Mottagare: Test Person  Lev. sätt: Hämtas
    10    10000001 TESTSKIVA 2500X1197X11                          4 ST           50,00        200,00   25,00%     50,00
    20    10000002  TESTREGEL 45X95X2500                      1 ST           30,00         30,00   25,00%      7,50
 Totalt följesedel                                                                               230,00
                   Summa exkl.moms                Moms %                  Moms kr    Summa inkl.moms
                                       230,00                        25,00 %                             57,50                287,50
 Fakturabelopp                     230,00                                --                         57,50              287,50
"""

MB_REMINDER = """                              PÅMINNELSE
     Typ       Nummer    datum     FF-datum   Text                                Återstående belopp     Nivå               Förf Dgr
  DMC     100001     26-01-01 26-01-01  DIS credit note                         1.000,00-    1               25
"""


def test_layouts_from_real_gaps():
    d = sp.parse_document("Elektroskandia", "credit", ES_CREDIT)
    assert d["status"] == "ok", d["warnings"]
    assert d["net_ore"] == -66600 and d["lines_net_ore"] == -66600  # credits reduce costs
    l = d["orders"][0]["lines"][0]
    assert l["e_number"] == "1234567" and l["qty"] == "6" and l["net_ore"] == -66600
    assert d["orders"][0]["job_candidates"] == [{"job": 1042, "kind": "exact", "field": "Beställarens referens"}]
    assert d["orders"][0]["order_no"] == "9000001"

    d = sp.parse_document("Ahlsell", "invoice", AH_TWO_PAGE)
    assert d["status"] == "ok", d["warnings"]  # totals come from the page that has them
    assert d["net_ore"] == 225000

    d = sp.parse_document("Hornbach", "invoice", HB_FS)
    assert d["status"] == "ok", d["warnings"]
    assert d["orders"][0]["order_no"] == "70000001" and len(d["orders"][0]["lines"]) == 2

    d = sp.parse_document("Malmbergs", "credit", MB_REMINDER)
    assert d["status"] == "skipped_type"  # a payment reminder is not an invoice
    print("ok test_layouts_from_real_gaps")


test_layouts_from_real_gaps()

KP_DOC = """                             FAKTURA                1000000001
 Er kontakt      Test Person               Kundnummer                 10001
 Fakturadatum             2026-01-02
 Artikel                                      Antal           á-pris                            Total

 100001         Testväxelriktare X                1          10 000,00                             10 000,00
 100002         Testbatteri modul             2           5 000,00                             10 000,00
               Slav
 100003        Utökad kredittid 20 dagar - 1% av                1              200,00                                  200,00
                  ordervärdet
 100004         Fraktkostnad                                 1           1 000,00                              1 000,00


 Moms                                               25 % av          21 200,00                             5 300,00
 Momspliktigt belopp            Moms             Att betala
KP Sverige AB                                                                                                       Org.nr: 559191-0004
"""

AP_DOC = """                                       Sida: 1 av 2
FAKTURA
Fakturanr:                       700001
Fakturadatum:                  2025-01-02
Beskrivning:             test@example.se
Extern referens:          Test Person                  246 51 Testort
Art.nr                          Beskrivning         Antal Enhet              á-pris    Ordernr  Rabatt%           Totalt

TEST-PANEL-1        Testpanel Bi-          10.00 STYCK          500.00 200000001                  5,000.00
                                          facial
Test Smart Meter X              Test Smart         1.00 STYCK         1,000.00 200000001                   1,000.00
                              Meter X

                                                           Parti-/serienr.                            Förfallodatum         Antal

                                         0ABCD12EF34GH56I                                               1.00

Aprilice AB                                  Organisationsnr: 556892-7080
                                       Sida: 2 av 2
FAKTURA
Art.nr                          Beskrivning         Antal Enhet              á-pris    Ordernr  Rabatt%           Totalt
Test-Cable-500m  Test cable         1.00 STYCK         2,000.00 200000001                   2,000.00
FRAKT                             Frakt                  1.00 STYCK         3,000.00 200000001  100%               0.00
                                    Momsspec                                        Momsbelopp
                                  Moms 25.00 % av 8,000.00                                     2,000.00
                                         Belopp exkl. moms                                             8,000.00
                                                 Total moms                                                    2,000.00
Aprilice AB                                  Organisationsnr: 556892-7080
"""


def test_kp_and_aprilice():
    d = sp.parse_document(None, "invoice", KP_DOC)
    assert d["supplier"] == "KP Sverige" and d["status"] == "ok", d["warnings"]
    assert d["invoice_number"] == "1000000001" and d["net_ore"] == 2120000
    ls = d["orders"][0]["lines"]
    assert [l["kind"] for l in ls] == ["item", "item", "charge", "charge"]
    assert ls[1]["description"] == "Testbatteri modul Slav" and ls[1]["qty"] == "2"

    d = sp.parse_document(None, "invoice", AP_DOC)
    assert d["supplier"] == "Aprilice" and d["status"] == "ok", d["warnings"]
    assert d["invoice_number"] == "700001" and d["net_ore"] == 800000
    o = d["orders"][0]
    assert o["order_no"] == "200000001" and len(o["lines"]) == 4
    assert o["lines"][0]["description"] == "Testpanel Bi- facial"
    assert o["lines"][3]["kind"] == "charge" and o["lines"][3]["net_ore"] == 0
    assert o["lines"][1]["article"] == "Test Smart Meter X"

    # an order confirmation from the same suppliers is never a cost
    assert sp.parse_document(None, "order", KP_DOC)["status"] == "skipped_type"
    assert sp.parse_document(None, "unknown", "ORDERBEKRÄFTELSE\nKP Sverige AB")["status"] == "skipped_unknown"
    print("ok test_kp_and_aprilice")


test_kp_and_aprilice()
