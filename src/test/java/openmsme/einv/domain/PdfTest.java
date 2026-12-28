package openmsme.einv.domain;

import static openmsme.einv.domain.Fixtures.KA_BUYER;
import static openmsme.einv.domain.Fixtures.NOW;
import static openmsme.einv.domain.Fixtures.TODAY;
import static openmsme.einv.domain.Fixtures.goods;
import static openmsme.einv.domain.Fixtures.sale;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import openmsme.einv.domain.Model.Document;

/** Risk: a printed document that looks valid when it is not; and a PDF that does not open. */
class PdfTest {

    private static String text(byte[] pdf) {
        return new String(pdf, StandardCharsets.ISO_8859_1);
    }

    /** Every xref entry points at the start of its object, and startxref at the table. */
    private static void wellFormed(byte[] pdf) {
        String s = text(pdf);
        assertTrue(s.startsWith("%PDF-1.4"));
        int start = Integer.parseInt(s.substring(s.lastIndexOf("startxref") + 10, s.lastIndexOf("%%EOF")).trim());
        assertTrue(s.startsWith("xref", start));
        Matcher m = Pattern.compile("(\\d{10}) 00000 n ").matcher(s.substring(start));
        int obj = 1;
        while (m.find()) {
            assertTrue(s.startsWith(obj + " 0 obj", Integer.parseInt(m.group(1))), "object " + obj);
            obj++;
        }
        assertTrue(obj > 5);
        Matcher len = Pattern.compile("/Length (\\d+) >>\nstream\n").matcher(s);
        while (len.find()) {
            assertTrue(s.startsWith("\nendstream", len.end() + Integer.parseInt(len.group(1))));
        }
    }

    @Test
    void aDocumentThatNeedsAnIrnAndHasNonePrintsAsNotValid() {
        Book b = Fixtures.inNet();
        Document d = Fixtures.issue(b, sale("INV/1", TODAY, KA_BUYER, goods("82077010", "10", "NOS", "1234.50", "345", "18")), TODAY);
        byte[] pdf = InvoicePdf.render(d, b.status(d), b.applicability(d));
        wellFormed(pdf);
        assertTrue(text(pdf).contains("NOT VALID AS AN INVOICE: NO IRN YET"));
        assertTrue(text(pdf).contains("(14,160.00)"));
        assertTrue(text(pdf).contains("(1,080.00)"));
        Book unknown = Fixtures.book(null, null);
        Document u = Fixtures.issue(unknown, sale("INV/1", TODAY, KA_BUYER, goods("82077010", "1", "NOS", "100", "0", "18")), TODAY);
        assertTrue(text(InvoicePdf.render(u, unknown.status(u), unknown.applicability(u))).contains("DRAFT: NOT TO BE ISSUED"));
    }

    @Test
    void withTheIrpReplyItCarriesTheIrnAndQrAndSaysTheSignatureWasNotChecked() {
        Book b = Fixtures.inNet();
        Document d = Fixtures.issue(b, sale("INV/1", TODAY, KA_BUYER, goods("82077010", "10", "NOS", "1234.50", "345", "18")), TODAY);
        b.recordIrn(1, Fixtures.replyFor(d, "2026-12-28 10:30:00"), NOW);
        String s = text(InvoicePdf.render(d, b.status(d), b.applicability(d)));
        assertFalse(s.contains("NOT VALID"));
        assertTrue(s.contains(Fixtures.IRN.substring(0, 32)) && s.contains(Fixtures.IRN.substring(32)));
        assertTrue(s.contains("112610012345678"));
        assertTrue(s.contains("NOT checked by this tool"));
        long squares = s.lines().filter(x -> x.endsWith(" re")).count();
        assertTrue(squares > 300, "QR modules drawn: " + squares);
        b.recordCancel(1, "2", "typo", NOW);
        assertTrue(text(InvoicePdf.render(d, b.status(d), b.applicability(d))).contains("IRN CANCELLED ON THE IRP"));
    }

    @Test
    void aBelowThresholdInvoicePrintsCleanWithTheReason() {
        Book small = Fixtures.book(1_00_00_000L, null);
        Document d = Fixtures.issue(small, sale("INV/1", TODAY, KA_BUYER, goods("82077010", "1", "NOS", "100", "0", "18")), TODAY);
        String s = text(InvoicePdf.render(d, small.status(d), small.applicability(d)));
        assertFalse(s.contains("NOT VALID"));
        assertTrue(s.contains("No IRN on this document"));
        assertTrue(s.contains("TAX INVOICE"));
    }

    @Test
    void manyLinesRunOverPagesWithTheBannerOnEach() {
        Book b = Fixtures.inNet();
        List<Book.LineIn> lines = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            lines.add(new Book.LineIn("Carbide insert grade P25, pack of ten, with a long description that has to wrap onto a second line " + i,
                    false, "82090010", 1000 + i, "PAC", 125050, 0, 1800));
        }
        Document d = Fixtures.issue(b, sale("INV/1", TODAY, KA_BUYER, lines.toArray(new Book.LineIn[0])), TODAY);
        byte[] pdf = InvoicePdf.render(d, b.status(d), b.applicability(d));
        wellFormed(pdf);
        String s = text(pdf);
        assertTrue(s.contains("page 2 of"));
        assertTrue(s.split("NOT VALID AS AN INVOICE", -1).length - 1 >= 2);
        assertTrue(s.contains("(" + Money.inr(d.total()) + ")"));
    }

    /** Crore-sized amounts fit their columns: each right-aligned figure starts inside its own column. */
    @Test
    void largeAmountsDoNotRunIntoTheNextColumn() {
        Book b = Fixtures.inNet();
        Document d = Fixtures.issue(b, sale("INV/1", TODAY, Fixtures.MH_BUYER, goods("82077010", "9999.999", "NOS", "99,999.99", "88,888.88", "18")), TODAY);
        String s = text(InvoicePdf.render(d, b.status(d), b.applicability(d)));
        Model.Line l = d.lines().get(0);
        // figure, left edge of its column (points from the page edge), as laid out in InvoicePdf
        Object[][] cols = {{Money.inr(l.pricePaise()), 36 + 205}, {Money.inr(l.discount()), 36 + 262}, {Money.inr(l.taxable()), 36 + 310},
            {Money.inr(l.igst()), 36 + 398}, {Money.inr(l.total()), 36 + 460}};
        assertEquals("99,99,10,911.12", cols[2][0]); // 9999.999 x 99,999.99 = 9,99,99,800.00, less 88,888.88
        for (Object[] c : cols) {
            Matcher m = Pattern.compile("([0-9.]+) [0-9.]+ Td \\(" + Pattern.quote((String) c[0]) + "\\)").matcher(s);
            assertTrue(m.find(), (String) c[0]);
            double x = Double.parseDouble(m.group(1));
            assertTrue(x > (int) c[1] + 2, c[0] + " starts at " + x + ", inside the column to its left");
        }
    }

    /** Review: the intra-state tax header ran into "GST %" on the printed page. */
    @Test
    void tableHeadersDoNotOverlap() {
        Book b = Fixtures.inNet();
        Document d = Fixtures.issue(b, sale("INV/1", TODAY, KA_BUYER, goods("82077010", "1", "NOS", "100", "0", "18")), TODAY);
        assertTrue(d.intra());
        String s = text(InvoicePdf.render(d, b.status(d), b.applicability(d)));
        Matcher m = Pattern.compile("([0-9.]+) [0-9.]+ Td " + Pattern.quote("(" + Pdf.escape("CGST/SGST (Rs)") + ")")).matcher(s);
        assertTrue(m.find(), "intra-state tax header");
        double gstPercentRightEdge = 36 + 398 - 4; // "GST %" is right-aligned to its column's edge
        assertTrue(Double.parseDouble(m.group(1)) >= gstPercentRightEdge, "starts at " + m.group(1));
    }

    @Test
    void wrapNeverExceedsTheWidthAndEscapesBrackets() {
        for (String line : Pdf.wrap("WWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWW and some (bracketed) words", 100, 8, true)) {
            assertTrue(Pdf.width(line, 8, true) <= 100, line);
        }
        assertEquals("a\\(b\\)\\\\", Pdf.escape("a(b)\\"));
    }
}
