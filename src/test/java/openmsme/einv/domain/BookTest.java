package openmsme.einv.domain;

import static openmsme.einv.domain.Fixtures.BIZ;
import static openmsme.einv.domain.Fixtures.KA_BUYER;
import static openmsme.einv.domain.Fixtures.MH_BUYER;
import static openmsme.einv.domain.Fixtures.TODAY;
import static openmsme.einv.domain.Fixtures.goods;
import static openmsme.einv.domain.Fixtures.sale;
import static openmsme.einv.domain.Fixtures.service;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;

import openmsme.einv.domain.Model.Document;
import openmsme.einv.domain.Model.Line;
import openmsme.einv.domain.Model.Party;
import openmsme.einv.domain.Model.Settings;

class BookTest {

    private static boolean has(Book.Computed c, String level, String text) {
        return c.issues().stream().anyMatch(i -> i.level().equals(level) && i.text().contains(text));
    }

    // ---------------------------------------------------------------- arithmetic

    @Test
    void intraStateSplitsIntoCgstAndSgstAfterTheDiscount() {
        Book b = Fixtures.inNet();
        Book.Computed c = b.compute(sale("INV/1", TODAY, KA_BUYER, goods("82077010", "10", "NOS", "1234.50", "345", "18")), TODAY);
        assertTrue(c.ok(), c.issues().toString());
        Line l = c.lines().get(0);
        assertEquals(1234500, l.gross());
        assertEquals(1200000, l.taxable());
        assertEquals(108000, l.cgst());
        assertEquals(108000, l.sgst());
        assertEquals(0, l.igst());
        assertEquals(1416000, c.total());
    }

    @Test
    void interStateIsIgstAndATieRoundsUpOnEachHead() {
        Book b = Fixtures.inNet();
        Book.Computed intra = b.compute(sale("INV/1", TODAY, KA_BUYER, goods("82077010", "2", "NOS", "175.10", "0", "5")), TODAY);
        assertEquals(876, intra.lines().get(0).cgst());
        assertEquals(876, intra.lines().get(0).sgst());
        assertEquals(36772, intra.total());
        Book.Computed inter = b.compute(sale("INV/1", TODAY, MH_BUYER, goods("82077010", "2", "NOS", "175.10", "0", "5")), TODAY);
        assertEquals(1751, inter.lines().get(0).igst());
        assertEquals(36771, inter.total());
        // place of supply overrides the buyer's state: a Maharashtra buyer taking delivery in Karnataka
        Book.Form f = sale("INV/1", TODAY, MH_BUYER, goods("82077010", "2", "NOS", "175.10", "0", "5"));
        Book.Form atKa = new Book.Form(f.supplyType(), f.docType(), f.number(), f.date(), f.party(), 29, null, "", "", null, "", f.lines(), null);
        assertEquals(876, b.compute(atKa, TODAY).lines().get(0).cgst());
    }

    @Test
    void fractionalQuantityIsExact() {
        Book b = Fixtures.inNet();
        Book.Computed c = b.compute(sale("INV/1", TODAY, MH_BUYER, goods("72269190", "12.345", "KGS", "99.99", "0", "18")), TODAY);
        assertEquals(123438, c.lines().get(0).taxable());
        assertEquals(22219, c.lines().get(0).igst());
        assertEquals(145657, c.total());
    }

    @Test
    void roundingToNothingIsSaidNotSilent() {
        Book b = Fixtures.inNet();
        Book.Computed c = b.compute(sale("INV/1", TODAY, MH_BUYER, goods("82077010", "1", "NOS", "0.09", "0", "5")), TODAY);
        assertTrue(has(c, "warn", "rounds to nothing"), c.issues().toString());
    }

    @Test
    void discountsAndRatesAreChecked() {
        Book b = Fixtures.inNet();
        assertTrue(has(b.compute(sale("INV/1", TODAY, KA_BUYER, goods("82077010", "1", "NOS", "100", "100.01", "18")), TODAY), "error", "discount"));
        assertTrue(has(b.compute(sale("INV/1", TODAY, KA_BUYER, goods("82077010", "1", "NOS", "100", "0", "17")), TODAY), "error", "not a GST rate"));
        assertTrue(has(b.compute(sale("INV/1", TODAY, KA_BUYER, goods("82077010", "1", "NOS", "100", "0", "12")), TODAY), "warn", "22 September 2025"));
        assertTrue(has(b.compute(sale("INV/1", TODAY, KA_BUYER, goods("82077010", "1", "NOS", "100", "0", "0")), TODAY), "error", "bill of supply"));
    }

    // ---------------------------------------------------------------- codes and numbers

    @Test
    void hsnAndSacRules() {
        Book big = Fixtures.inNet();
        assertTrue(has(big.compute(sale("INV/1", TODAY, KA_BUYER, goods("8207", "1", "NOS", "100", "0", "18")), TODAY), "error", "at least 6"));
        Book noAato = Fixtures.book(6_00_00_000L, null);
        assertTrue(has(noAato.compute(sale("INV/1", TODAY, KA_BUYER, goods("8207", "1", "NOS", "100", "0", "18")), TODAY), "warn", "Enter your AATO"));
        Book small = Fixtures.book(6_00_00_000L, 4_00_00_000L);
        assertTrue(small.compute(sale("INV/1", TODAY, KA_BUYER, goods("8207", "1", "NOS", "100", "0", "18")), TODAY).ok());
        assertTrue(has(big.compute(sale("INV/1", TODAY, KA_BUYER, goods("998313", "1", "NOS", "100", "0", "18")), TODAY), "error", "service code"));
        assertTrue(has(big.compute(sale("INV/1", TODAY, KA_BUYER, service("847130", "1", "100", "18")), TODAY), "error", "starts with 99"));
        assertTrue(has(big.compute(sale("INV/1", TODAY, KA_BUYER, goods("82077O10", "1", "NOS", "100", "0", "18")), TODAY), "error", "4, 6 or 8 digits"));
        assertTrue(has(big.compute(sale("INV/1", TODAY, KA_BUYER, goods("82077010", "1", "", "100", "0", "18")), TODAY), "error", "need a unit"));
        assertTrue(big.compute(sale("INV/1", TODAY, KA_BUYER, service("998313", "1", "100", "18")), TODAY).ok());
    }

    @Test
    void numbersAreUniqueInAYearAndLookAlikesAreNamed() {
        Book b = Fixtures.inNet();
        Fixtures.issue(b, sale("INV/12", TODAY, KA_BUYER, goods("82077010", "1", "NOS", "100", "0", "18")), TODAY);
        assertTrue(has(b.compute(sale("inv/12", TODAY, MH_BUYER, goods("82077010", "1", "NOS", "100", "0", "18")), TODAY), "error", "already used"));
        Book.Computed look = b.compute(sale("INV-12", TODAY, MH_BUYER, goods("82077010", "1", "NOS", "100", "0", "18")), TODAY);
        assertTrue(look.ok());
        assertTrue(has(look, "warn", "looks like INV/12"));
        // a new financial year starts the count again
        LocalDate april = LocalDate.of(2027, 4, 2);
        assertTrue(b.compute(sale("INV/12", april, KA_BUYER, goods("82077010", "1", "NOS", "100", "0", "18")), april).ok());
        for (String bad : new String[] {"0INV1", "/1", "-1", "INV 1", "INV/1234567890123", "", "INV#1"}) {
            assertTrue(has(b.compute(sale(bad, TODAY, KA_BUYER, goods("82077010", "1", "NOS", "100", "0", "18")), TODAY), "error", "document number"), bad);
        }
        assertEquals("INV/13", b.suggestNumber("INV", TODAY));
        assertEquals("CN/1", b.suggestNumber("CRN", TODAY));
        assertEquals("INV/1", b.suggestNumber("INV", april));
    }

    @Test
    void theOtherPartyIsChecked() {
        Book b = Fixtures.inNet();
        assertTrue(has(b.compute(sale("INV/1", TODAY, BIZ, goods("82077010", "1", "NOS", "100", "0", "18")), TODAY), "error", "your own"));
        String typo = KA_BUYER.substring(0, 14) + (KA_BUYER.charAt(14) == 'A' ? 'B' : 'A');
        assertTrue(has(b.compute(sale("INV/1", TODAY, typo, goods("82077010", "1", "NOS", "100", "0", "18")), TODAY), "error", "check character"));
        assertTrue(has(b.compute(sale("INV/1", TODAY, "", goods("82077010", "1", "NOS", "100", "0", "18")), TODAY), "error", "buyer's GSTIN"));
    }

    @Test
    void onlyLatinTextIsTakenBecauseThePdfCannotPrintTheRest() {
        Book b = Fixtures.inNet();
        Book.Form f = sale("INV/1", TODAY, KA_BUYER, new Book.LineIn("चावल 25 kg", false, "10063020", 1000, "BAG", 100000, 0, 500));
        assertTrue(has(b.compute(f, TODAY), "error", "cannot print"));
        Book.Form ok = sale("INV/1", TODAY, KA_BUYER, new Book.LineIn("Café crème, 25 kg", false, "09012110", 1000, "BAG", 100000, 0, 500));
        assertTrue(b.compute(ok, TODAY).ok());
    }

    @Test
    void datesInTheFutureAndAPageLeftOpenOvernightAreCaught() {
        Book b = Fixtures.inNet();
        assertTrue(has(b.compute(sale("INV/1", TODAY.plusDays(1), KA_BUYER, goods("82077010", "1", "NOS", "100", "0", "18")), TODAY), "error", "after today"));
        Book.Form f = sale("INV/1", TODAY.minusDays(1), KA_BUYER, goods("82077010", "1", "NOS", "100", "0", "18"));
        Book.Form stale = new Book.Form(f.supplyType(), f.docType(), f.number(), f.date(), f.party(), null, null, "", "", null, "", f.lines(), TODAY.minusDays(1));
        assertTrue(has(b.compute(stale, TODAY), "error", "page was opened"));
        assertTrue(b.compute(f, TODAY).ok(), "a back date typed on purpose is allowed");
    }

    // ---------------------------------------------------------------- applicability

    @Test
    void applicabilityAlwaysCarriesItsRuleAndNeverGuessesNo() {
        LocalDate d = TODAY;
        assertEquals("UNKNOWN", Fixtures.book(null, null).applicability("B2B", d).status());
        Book exact = Fixtures.book(5_00_00_000L, null);
        assertEquals("NOT_REQUIRED", exact.applicability("B2B", d).status(), "exactly Rs 5 crore does not exceed it");
        Book over = new Book();
        over.saveSettings(new Settings(exact.settings.business(), 5_00_00_000_01L, null, ""));
        assertEquals("REQUIRED", over.applicability("B2B", d).status());
        assertTrue(over.applicability("B2B", d).reason().contains("Notification 10/2023"));
        assertEquals("UNKNOWN", over.applicability("B2B", LocalDate.of(2023, 7, 31)).status());
    }

    /** Review: the rule is turnover in a PRECEDING year, so the year it is crossed is not yet in the net. */
    @Test
    void theReasonSaysEInvoicingStartsTheYearAfterTheThresholdIsCrossed() {
        String below = Fixtures.book(5_00_00_000L, null).applicability("B2B", TODAY).reason();
        assertFalse(below.contains("from the year it does"), below);
        assertTrue(below.contains("from the financial year after") && below.contains("preceding financial year"), below);
        assertTrue(Fixtures.book(null, null).applicability("B2B", TODAY).reason().contains("completed financial year"));
    }

    @Test
    void selfInvoicesFollowNotification04Of2026() {
        Book b = Fixtures.inNet();
        assertEquals("NOT_REQUIRED", b.applicability("RCMDOM", LocalDate.of(2026, 12, 14)).status());
        assertEquals("OPTIONAL", b.applicability("RCMDOM", LocalDate.of(2026, 12, 15)).status());
        assertEquals("OPTIONAL", b.applicability("RCMIMP", LocalDate.of(2026, 12, 31)).status());
        assertEquals("REQUIRED", b.applicability("RCMIMP", LocalDate.of(2027, 1, 1)).status());
        assertTrue(b.applicability("RCMIMP", LocalDate.of(2027, 1, 1)).reason().contains("04/2026"));
        assertEquals("NOT_REQUIRED", Fixtures.book(4_00_00_000L, null).applicability("RCMDOM", LocalDate.of(2027, 1, 5)).status(),
                "smaller businesses are not affected");
        assertEquals("UNKNOWN", Fixtures.book(null, null).applicability("RCMDOM", LocalDate.of(2027, 1, 5)).status());
    }

    @Test
    void theThirtyDayWindowCountsTheDocumentDateAsDayOne() {
        Book big = Fixtures.book(12_00_00_000L, 10_00_00_000L);
        LocalDate doc = LocalDate.of(2026, 4, 1);
        assertEquals(null, big.reportingWindow(doc, LocalDate.of(2026, 4, 30)));
        assertEquals("error", big.reportingWindow(doc, LocalDate.of(2026, 5, 1)).level());
        Book.Computed late = big.compute(sale("INV/1", doc, KA_BUYER, goods("82077010", "1", "NOS", "100", "0", "18")), LocalDate.of(2026, 5, 1));
        assertFalse(late.ok());
        assertEquals("warn", Fixtures.book(12_00_00_000L, null).reportingWindow(doc, LocalDate.of(2026, 5, 1)).level());
        assertEquals(null, Fixtures.book(12_00_00_000L, 9_99_99_999L).reportingWindow(doc, LocalDate.of(2026, 5, 1)));
    }

    // ---------------------------------------------------------------- self-invoices

    @Test
    void importOfServicesIsAlwaysIgstServicesOnlyWithACountry() {
        Book b = Fixtures.inNet();
        LocalDate jan = LocalDate.of(2027, 1, 4);
        Book.Computed c = b.compute(Fixtures.selfImport("SI/1", jan, "us", service("997331", "1", "84,000", "18")), jan);
        assertTrue(c.ok(), c.issues().toString());
        assertEquals(1512000, c.lines().get(0).igst());
        assertEquals(0, c.lines().get(0).cgst());
        assertEquals(Model.FOREIGN, c.seller().state());
        assertEquals("999999", c.seller().pin());
        assertEquals(BIZ, c.buyer().gstin());
        assertEquals(29, c.pos());
        assertTrue(has(b.compute(Fixtures.selfImport("SI/1", jan, "", service("997331", "1", "84000", "18")), jan), "error", "two-letter"));
        assertTrue(has(b.compute(Fixtures.selfImport("SI/1", jan, "IN", service("997331", "1", "84000", "18")), jan), "error", "two-letter"));
        assertTrue(has(b.compute(Fixtures.selfImport("SI/1", jan, "US", goods("84713010", "1", "NOS", "84000", "0", "18")), jan), "error", "services only"));
        assertEquals("REQUIRED", c.applicability().status());
    }

    @Test
    void domesticSelfInvoiceComparesTheSuppliersStateWithThePlaceOfSupply() {
        Book b = Fixtures.inNet();
        LocalDate jan = LocalDate.of(2027, 1, 4);
        Book.Computed same = b.compute(Fixtures.selfDomestic("SI/1", jan, 29, goods("39151000", "250", "KGS", "18", "0", "5")), jan);
        assertTrue(same.ok(), same.issues().toString());
        assertEquals(11250, same.lines().get(0).cgst());
        Book.Computed other = b.compute(Fixtures.selfDomestic("SI/1", jan, 33, goods("39151000", "250", "KGS", "18", "0", "5")), jan);
        assertEquals(22500, other.lines().get(0).igst());
        Book.Form f = Fixtures.selfDomestic("SI/1", jan, 29, goods("39151000", "250", "KGS", "18", "0", "5"));
        Book.Form registered = new Book.Form("RCMDOM", "INV", "SI/1", jan, new Party(KA_BUYER, "Registered Seller", "", "1 Road", "", "Hosur", "635109", 29),
                null, null, "", "", null, "", f.lines(), null);
        assertTrue(has(b.compute(registered, jan), "error", "issues its own invoice"));
        assertThrows(IllegalArgumentException.class, () -> b.compute(new Book.Form("RCMDOM", "CRN", "SI/1", jan, f.party(), null, null, "", "X/1", jan, "", f.lines(), null), jan));
    }

    // ---------------------------------------------------------------- the register

    @Test
    void issuedDocumentsKeepTheirPartiesAndSeriesSeparate() {
        Book b = Fixtures.inNet();
        Document d = Fixtures.issue(b, sale("INV/1", TODAY, KA_BUYER, goods("82077010", "1", "NOS", "100", "0", "18")), TODAY);
        Party was = d.seller();
        b.saveSettings(new Settings(new Party(BIZ, "Suvarna Tools (renamed) Pvt Ltd", "", "New address", "", "Peenya", "560058", 0),
                b.settings.highestTurnover(), b.settings.aato(), ""));
        assertEquals(was, b.doc(1).seller());
        assertEquals("IRN_NEEDED", b.status(d));
        assertThrows(IllegalStateException.class, () -> b.issue(b.compute(sale("INV/1", TODAY, KA_BUYER, goods("82077010", "1", "NOS", "100", "0", "18")), TODAY), Fixtures.NOW));
        assertEquals(1, b.docs.size());
    }

    @Test
    void notesReferToTheirInvoiceAndTheLateCreditIsWarned() {
        Book b = Fixtures.inNet();
        LocalDate inv = LocalDate.of(2026, 12, 10);
        Fixtures.issue(b, sale("INV/1", inv, KA_BUYER, goods("82077010", "1", "NOS", "100", "0", "18")), TODAY);
        Book.Computed ok = b.compute(Fixtures.note("CRN", "CN/1", TODAY, KA_BUYER, "INV/1", inv, goods("82077010", "1", "NOS", "10", "0", "18")), TODAY);
        assertTrue(ok.ok(), ok.issues().toString());
        assertTrue(has(b.compute(Fixtures.note("CRN", "CN/1", TODAY, MH_BUYER, "INV/1", inv, goods("82077010", "1", "NOS", "10", "0", "18")), TODAY), "error", "was issued to"));
        assertTrue(has(b.compute(Fixtures.note("CRN", "CN/1", TODAY, KA_BUYER, "INV/1", inv.plusDays(1), goods("82077010", "1", "NOS", "10", "0", "18")), TODAY), "error", "dated 2026-12-10"));
        assertTrue(has(b.compute(Fixtures.note("DBN", "DN/1", TODAY, KA_BUYER, "OLD/9", LocalDate.of(2026, 6, 1), goods("82077010", "1", "NOS", "10", "0", "18")), TODAY), "warn", "not in this register"));
        assertTrue(has(b.compute(Fixtures.note("CRN", "CN/1", inv.minusDays(1), KA_BUYER, "INV/1", inv, goods("82077010", "1", "NOS", "10", "0", "18")), TODAY), "error", "before the invoice"));
        Book.Computed late = b.compute(Fixtures.note("CRN", "CN/1", TODAY, KA_BUYER, "OLD/9", LocalDate.of(2025, 3, 20), goods("82077010", "1", "NOS", "10", "0", "18")), TODAY);
        assertTrue(has(late, "warn", "Section 34(2)"));
        assertEquals("REQUIRED", ok.applicability().status());
    }

    @Test
    void voidKeepsTheNumberAndNeedsAReason() {
        Book b = Fixtures.inNet();
        Document d = Fixtures.issue(b, sale("INV/1", TODAY, KA_BUYER, goods("82077010", "1", "NOS", "100", "0", "18")), TODAY);
        assertThrows(IllegalArgumentException.class, () -> b.recordVoid(1, " ", Fixtures.NOW));
        b.recordVoid(1, "price typed wrong before upload", Fixtures.NOW);
        assertEquals("VOID", b.status(d));
        assertTrue(has(b.compute(sale("INV/1", TODAY, KA_BUYER, goods("82077010", "1", "NOS", "100", "0", "18")), TODAY), "error", "never reused"));
        Book small = Fixtures.book(1_00_00_000L, null);
        Fixtures.issue(small, sale("INV/1", TODAY, KA_BUYER, goods("82077010", "1", "NOS", "100", "0", "18")), TODAY);
        assertThrows(IllegalStateException.class, () -> small.recordVoid(1, "x", Fixtures.NOW), "valid without an IRN: correct it with a credit note");
        assertThrows(IllegalStateException.class, () -> small.recordIrn(1, Fixtures.replyFor(small.doc(1), "2026-12-28 10:30:00"), Fixtures.NOW));
    }

    @Test
    void settingsRefuseAnAatoAboveTheHighestTurnover() {
        Book b = Fixtures.inNet();
        assertThrows(IllegalArgumentException.class, () -> b.saveSettings(new Settings(b.settings.business(), 1_00L, 2_00L, "")));
        assertThrows(IllegalArgumentException.class, () -> b.saveSettings(new Settings(b.settings.business(), null, null, "not a key")));
        assertTrue(List.of(b.settings.business().state()).contains(29));
    }
}
