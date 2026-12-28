# e-Invoice IRN + QR Generator (NIC IRP)

A simple GST invoice form for Indian businesses that have just come into the e-invoice net and have no ERP that does it. You fill in a B2B tax invoice, credit note, debit note or reverse-charge self-invoice. The tool works out the tax, says whether the document needs an IRN and on which rule, makes the **e-invoice file** for the Invoice Registration Portal (IRP), **checks the IRP's signed reply** against the document, and prints the **e-invoice PDF** with the IRN, acknowledgement and QR code.

One Java jar, nothing outside the JDK, no network access, one JSON file on your own machine.

Part of [Open MSME](https://sreenivas-sadhu-prabhakara.github.io/openmsme/), free open-source tools for micro and small businesses in India and the Philippines. Explainer: <https://sreenivas-sadhu-prabhakara.github.io/e-invoice-irn-qr-generator-nic/>

## This tool does not call the IRP and does not create an IRN

The catalog entry asked for a form that *calls* the NIC IRP (sandbox, then production). This build does not, on purpose:

- Open MSME tools make no outbound network connection, and the IRP's API needs credentials registered through a GSP, which this tool cannot hold or test.
- Only the IRP issues an IRN and signs the QR. A locally made IRN would be a fake, and a B2B invoice with a fake IRN costs the buyer the input tax credit.

So you upload the file the tool makes, through your GSP, your accounting software or the IRP's own tool, and paste the IRP's reply back. The tool then compares every field the IRP certified in the signed QR (seller and buyer GSTIN, number, type, date, total, line count, main HSN, IRN) with the document and refuses a reply that does not match, naming the field. If you put the IRP's public key under Settings, it also verifies the RS256 signature. Without the key, the PDF says the signature was not checked.

## What it does

- **Three kinds of document.** B2B sales (`SupTyp` B2B: tax invoice INV, credit note CRN, debit note DBN). Self-invoices for a reverse-charge purchase from an unregistered supplier in India (RCMDOM) and for an import of services (RCMIMP), new in schema 1.2.
- **Tax.** CGST + SGST when the place of supply is the supplier's state, IGST otherwise; an import of services is always IGST. Discount per line. Integer paise, half up, once per line and separately per tax head; totals are sums of lines.
- **IRN applicability**, with its rule, on every document: *needed*, *optional* (self-invoices from 15 to 31 December 2026), *not needed* or *cannot tell yet*.
- **IRP reporting window.** With AATO of Rs 10 crore or more, a document older than 30 days (its date is day 1) cannot be issued or exported.
- **Register.** Append-only: no edit, no delete. Numbers are typed (the next one is suggested), unique per financial year, and look-alikes (`INV/12`, `inv-12`) are named. A cancellation made on the IRP can be recorded only inside the 24-hour window; a document that never got its IRN can be voided and its number stays used.
- **PDF.** A4, this tool's own layout, with the QR drawn by the tool's own encoder from the IRP's signed text.

## How it could mislead you, and what it does about each

| Risk | What the tool does | Tests |
|---|---|---|
| An invoice looks valid when it is not | Never generates an IRN. Until a reply is recorded, an invoice that needs one prints **NOT VALID AS AN INVOICE: NO IRN YET** on every page; "cannot tell" prints **DRAFT**; cancelled and void say so. | `IrpTest.noIrnOfTheToolsOwnMaking`, `PdfTest.aDocumentThatNeedsAnIrnAndHasNonePrintsAsNotValid`, `PdfTest.manyLinesRunOverPagesWithTheBannerOnEach` |
| The IRN of another invoice, or an altered reply | Cross-checks each certified QR field; refuses an AckDt in the future or before the document date; verifies the signature when the key is on file; the PDF states whether it did. | `SignedTest` (7 tests) |
| "No IRN needed" when one is | No turnover means *cannot tell*. Exactly Rs 5 crore does not exceed it. Self-invoices: not before 15 Dec 2026, optional to 31 Dec, needed from 1 Jan 2027 for businesses over the threshold. | `BookTest.applicabilityAlwaysCarriesItsRuleAndNeverGuessesNo`, `BookTest.selfInvoicesFollowNotification04Of2026`, `BookTest.theThirtyDayWindowCountsTheDocumentDateAsDayOne` |
| Wrong tax | Paise and thousandths as integers, half up per line and head, IGST for imports of services; "1,5", "1,00,00", "80,50" are refused, not read as 15, 10,000 or 8,050; a tax that rounds to nothing is said. | `MoneyTest`, `BookTest.intraState…`, `…interState…`, `…fractionalQuantity…`, `…roundingToNothing…` |
| A number or code the IRP or Rule 46 refuses | Number shape, once a year, look-alikes named; 6-digit HSN above Rs 5 crore AATO; SAC must start with 99; goods need a unit; GSTIN check character. | `BookTest.numbersAreUnique…`, `BookTest.hsnAndSacRules`, `BookTest.theOtherPartyIsChecked` |
| A layout taken for the official one, or a character the PDF cannot print | The IRP layout is in one file (`Irp.java`) and the screen says it is the tool's own; text outside Latin-1 is refused at entry because Helvetica would print it wrongly. | `IrpTest`, `BookTest.onlyLatinTextIsTaken…` |

## Who it's for

GST-registered micro, small and medium businesses in India whose turnover has crossed Rs 5 crore in some year and who issue a modest number of B2B invoices, plus their accountants. Also businesses in the e-invoice net that pay reverse charge to unregistered suppliers or import services, which need IRNs on self-invoices from 1 January 2027.

## The named rules it implements

| Rule | What the tool does with it | Figure (editable under Settings) | Source, date read |
|---|---|---|---|
| Rule 48(4) CGST Rules; Notification 13/2020-CT as amended by 10/2023-CT | IRN needed for B2B when the highest aggregate turnover of any completed (preceding) financial year from 2017-18 **exceeds** the threshold | Rs 5 crore, from 1 Aug 2023 | [Dhruva Advisors, 57th GST Council note](https://www.dhruvaadvisors.com/wp-content/uploads/2026/11/57th-GST-Council-Meeting.pdf), via the Open MSME law check of 22 Dec 2026 (unchanged in 2026) |
| Rule 48(5) CGST Rules | An invoice that needed an IRN and has none is not an invoice: printed as NOT VALID | none | via [taxgst.in on RCM self-invoices](https://taxgst.in/e-invoicing-rcm-self-invoices-january-2027/), read 29 Dec 2026 |
| GSTN advisory on the time limit for reporting e-invoices | Refuses to issue or export a document outside the window when AATO is Rs 10 crore or more; document date = day 1 | 30 days, Rs 10 crore, from 1 Apr 2025 | [Maharashtra GST copy of the advisory](https://www.mahagst.gov.in/public/uploads/gstnadvisory/1760531580_293%20Advisory%20Time%20Limit%20for%20Reporting%20e%20Invoice%20on%20the%20IRP%20Portal%20%20Lowering%20of%20Threshold%20to%20AATO%2010%20Crores%20and%20Above.pdf), via the law check of 22 Dec 2026 |
| Notification 04/2026-CT and 05/2026-CT (26 Oct 2026); schema version 1.2 | Supply types RCMDOM and RCMIMP; schema 1.2 for every self-invoice and for invoices dated from 1 Jan 2027, 1.1 before | IRP takes them from 15 Dec 2026; IRN needed from 1 Jan 2027 | [taxgst.in](https://taxgst.in/e-invoicing-rcm-self-invoices-january-2027/) and [Dhruva Advisors](https://www.dhruvaadvisors.com/wp-content/uploads/2026/11/57th-GST-Council-Meeting.pdf), via the law check of 22 Dec 2026; [taxgst.in on the voluntary period](https://taxgst.in/november-gstr-3b-due-20-december-2026/) |
| Self-invoice field rules (GSP note on GSTN advisory 678) | Supplier GSTIN `URP`, `RegRev` Y; RCMIMP services only, always inter-state, `OrgCntry` on every item | none | [GSTZen, "RCM e-Invoice", 27 Oct 2026](https://gstzen.in/a/rcm-e-invoice.html), read 29 Dec 2026. A GSP's note, not the advisory itself |
| Notification 78/2020-Central Tax | A 4-digit HSN is refused when AATO exceeds Rs 5 crore, warned when AATO is not entered | Rs 5 crore: 6 digits | [GST Council copy](https://www.gstcouncil.gov.in/sites/default/files/2024-05/notfctn-78-central-tax-english-2020.pdf), as found by the sibling tool on 28 Dec 2026 |
| GST e-invoice FAQ version 1.3 (GSTN, 11 Nov 2020), Q11 and cancellation | No e-invoice for a wholly nil-rated or exempt supply; IRN cancellation within 24 hours | 24 hours | [West Bengal Commercial Taxes copy](https://comtax.wb.gov.in/GST/e-invoicing/GST%20e-invoice%20System%20-%20FAQs%20-%20Version%201.3%20Dt.%2011-11-2020.pdf), as read by the sibling tool on 28 Dec 2026 |
| Notification 9/2025-Central Tax (Rate), from 22 Sep 2025 | A 12% or 28% line dated from 22 Sep 2025 is warned about | none | via the Open MSME law check of 22 Dec 2026 |
| Section 34(2) CGST Act | Warns on a credit note dated after 30 November following the year of the original supply | 30 November | [CBIC text of section 34](https://taxinformation.cbic.gov.in/content/html/tax_repository/gst/acts/2017_CGST_act/active/chapter7/section34_v1.00.html), as read by the sibling tool on 29 Dec 2026 |
| Rule 46 CGST Rules | Number of up to 16 characters (letters, digits, / and -), unique per financial year; the printed particulars | 16 characters | Rule text not re-opened for this build |
| GSTN advisories of June 2026 on ship-to GSTIN | Ship-to address and GSTIN are optional, not compulsory (reported on hold since late July 2026) | none | [Busy, 11 Aug 2026](https://busy.in/business-updates/e-way-bill-changes-2026-gstn-puts-august-updates-on-hold/), via the law check of 22 Dec 2026 |

**Not checked against a source** and marked so in the code: the state code 96 and PIN 999999 written for a supplier outside India (the export-buyer convention), the list of GST rates a line may carry, the UQC unit list, the cancellation reason codes 1 to 4, and which line the IRP takes as `MainHsnCode` (the tool accepts the HSN of the line with the highest taxable value or the highest total).

## Install and run

Java 21 or later and Maven.

```sh
mvn -q package
java -jar target/e-invoice-irn-qr-generator-nic.jar
# open http://127.0.0.1:8080/

java -jar target/e-invoice-irn-qr-generator-nic.jar -addr 127.0.0.1:8469 -data ~/e-invoices.json
mvn -q test
```

Start under **Settings**: your GSTIN, name and address, your highest turnover of any completed financial year since 2017-18 (the year you are in does not count until it ends), and last year's aggregate turnover (AATO).

Data is one JSON file at the `-data` path, shown under Settings. It is written atomically with owner-only permissions (`rw-------`), so the people who can read it are you, anyone using your user account, and the machine's administrators. It holds your buyers' and suppliers' names, addresses and GSTINs and the IRP's replies. Downloaded file names carry the document number only. An empty, cut-off or foreign file is refused with a message and never opened as an empty register. The server binds to loopback.

## Scope and accuracy (what it does not do)

- **It does not call the IRP or a GSP**, and cannot make an IRN or a signed QR.
- **Not covered:** exports, SEZ and deemed exports, B2C invoices and the B2C dynamic QR, cess, invoice-level discounts, other charges and rounding off (`RndOffAmt` is 0), bills of supply, credit or debit notes on self-invoices, a registered supplier's invoice on which the buyer pays reverse charge (`RegRev` is N on every B2B document), e-way bills, and the Rule 47A time limit for self-invoices.
- **Rates are yours.** The tool checks that a rate is one of the GST rates, not that it is right for the HSN.
- **The IRP file layout** is this tool's own working rendition of the field names of FORM GST INV-01, kept in one file (`Irp.java`). It was not validated against the published schema 1.2 file, a GSP sandbox or a live IRP. The IRP checks every file on upload and refuses what it does not accept.
- **The signed QR payload shape** (a JWT whose `data` member holds the certified fields) follows the IRP documentation as the Open MSME siblings read it. It was tested on replies made up for testing, never on a real IRP reply.
- **Applicability uses one "highest turnover" figure**, not the turnover of the years before each document. A document from before the threshold was crossed shows as needing an IRN: this errs on the safe side.
- **The PDF** is this tool's own layout, not a prescribed form, in the standard Helvetica font, so text must be in Latin letters. Its QR is about 64 mm wide; a rasterised copy decoded at about 200 dpi in testing, not at 150 dpi. A printed copy was not scanned with a phone.
- **Judgement calls:** a number may be any you type, as long as it is unique that year; a document that needed no IRN cannot be voided (use a credit note); self-invoices without an IRN can be voided.
- Dates and times are India Standard Time. It is not tax advice, and using it does not make anyone compliant.

## Sibling tools

- [Offline HSN/SAC + GST-rate finder](https://sreenivas-sadhu-prabhakara.github.io/offline-hsn-sac-gst-rate-finder/), to research a code and rate before you enter it.
- [GSTIN bulk validator + vendor filing-risk check](https://sreenivas-sadhu-prabhakara.github.io/gstin-bulk-validator-vendor-filing-risk/).

## Layout

`src/main/java/openmsme/einv/domain` holds all the rules as pure logic: `Book` (register, documents, applicability, numbers), `Money`, `Gstin`, `Irp` (the only file that knows the IRP layout), `Signed` (reply parsing, QR decoding, cross-check, signature), `Qr` (encoder), `Pdf` (a minimal PDF writer) and `InvoicePdf` (the printed page). `app/` holds the HTTP server, the JSON file store and the codec. `src/main/resources/web` holds the interface, and `docs/` the explainer page. Tests are under `src/test`; `golden.txt` there was generated by the segno QR encoder (`gen.py` beside it) for an earlier Open MSME tool and copied unchanged. `Qr`, `Json`, `Gstin`, `Signed` and `Store` are ported from the Open MSME FPO e-invoice bridge.

MIT licensed.
