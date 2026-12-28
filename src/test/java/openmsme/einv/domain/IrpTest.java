package openmsme.einv.domain;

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

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import openmsme.einv.domain.Model.Document;
import openmsme.einv.domain.Model.Party;

/** The IRP file: the fields this tool writes, sums that agree, and no IRN of its own making anywhere. */
class IrpTest {

    @SuppressWarnings("unchecked")
    private static Map<String, Object> m(Object o) {
        return (Map<String, Object>) o;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> l(Object o) {
        return (List<Object>) o;
    }

    @Test
    void aB2bInvoiceInDecemberIsVersion11AndItsSumsAgree() {
        Book b = Fixtures.inNet();
        Document d = Fixtures.issue(b, sale("INV/7", TODAY, MH_BUYER, goods("82077010", "10", "NOS", "1234.50", "345", "18"),
                goods("72269190", "12.345", "KGS", "99.99", "0", "18")), TODAY);
        Map<String, Object> p = Json.parseObject(Json.write(Irp.payload(d, b.applicability(d), b.params)));
        assertEquals("1.1", p.get("Version"));
        assertEquals("B2B", m(p.get("TranDtls")).get("SupTyp"));
        assertEquals("N", m(p.get("TranDtls")).get("RegRev"));
        assertEquals("28/12/2026", m(p.get("DocDtls")).get("Dt"));
        assertEquals("27", m(p.get("BuyerDtls")).get("Pos"));
        assertEquals(Fixtures.BIZ, m(p.get("SellerDtls")).get("Gstin"));
        BigDecimal sum = BigDecimal.ZERO;
        for (Object o : l(p.get("ItemList"))) {
            Map<String, Object> it = m(o);
            assertEquals(0, ((BigDecimal) it.get("AssAmt")).compareTo(((BigDecimal) it.get("TotAmt")).subtract((BigDecimal) it.get("Discount"))));
            sum = sum.add((BigDecimal) it.get("TotItemVal"));
        }
        Map<String, Object> v = m(p.get("ValDtls"));
        assertEquals(0, sum.compareTo((BigDecimal) v.get("TotInvVal")));
        // by hand: 12,000.00 + 2,160.00 IGST, and 12.345 x 99.99 = 1,234.38 + 222.19 IGST; total 15,616.57
        assertEquals(0, new BigDecimal("15616.57").compareTo((BigDecimal) v.get("TotInvVal")));
        assertFalse(p.containsKey("ShipDtls"));
    }

    @Test
    void fromJanuary2027AndForEverySelfInvoiceTheVersionIs12() {
        Book b = Fixtures.inNet();
        LocalDate jan = LocalDate.of(2027, 1, 4);
        Document inv = Fixtures.issue(b, sale("INV/1", jan, KA_BUYER, goods("82077010", "1", "NOS", "100", "0", "18")), jan);
        assertEquals("1.2", Irp.payload(inv, b.applicability(inv), b.params).get("Version"));
        LocalDate dec = LocalDate.of(2026, 12, 20);
        Document self = Fixtures.issue(b, Fixtures.selfDomestic("SI/1", dec, 33, goods("39151000", "250", "KGS", "18", "0", "5")), TODAY);
        Map<String, Object> p = Irp.payload(self, b.applicability(self), b.params);
        assertEquals("1.2", p.get("Version"));
        assertEquals("RCMDOM", m(p.get("TranDtls")).get("SupTyp"));
        assertEquals("Y", m(p.get("TranDtls")).get("RegRev"));
        assertEquals("URP", m(p.get("SellerDtls")).get("Gstin"));
        assertEquals("33", m(p.get("SellerDtls")).get("Stcd"));
        assertEquals(Fixtures.BIZ, m(p.get("BuyerDtls")).get("Gstin"));
        assertEquals("29", m(p.get("BuyerDtls")).get("Pos"));
    }

    @Test
    void importOfServicesCarriesTheCountryOnEveryItem() {
        Book b = Fixtures.inNet();
        LocalDate jan = LocalDate.of(2027, 1, 4);
        Document d = Fixtures.issue(b, Fixtures.selfImport("SI/1", jan, "SG", service("997331", "1", "84000", "18"), service("998313", "2", "1000", "18")), jan);
        Map<String, Object> p = Irp.payload(d, b.applicability(d), b.params);
        assertEquals("96", m(p.get("SellerDtls")).get("Stcd"));
        assertEquals(999999, m(p.get("SellerDtls")).get("Pin"));
        for (Object o : l(p.get("ItemList"))) {
            assertEquals("SG", m(o).get("OrgCntry"));
            assertEquals("Y", m(o).get("IsServc"));
            assertFalse(m(o).containsKey("Unit"));
        }
        assertEquals(0, new BigDecimal("15480.00").compareTo((BigDecimal) m(p.get("ValDtls")).get("IgstVal")));
    }

    @Test
    void notesCarryTheirInvoiceAndShipToIsOptional() {
        Book b = Fixtures.inNet();
        Book.Form f = Fixtures.note("DBN", "DN/1", TODAY, KA_BUYER, "OLD/9", LocalDate.of(2026, 11, 2), goods("82077010", "1", "NOS", "50", "0", "18"));
        Party ship = new Party("", "Deccan Auto Plant 2", "", "Plot 7, KIADB", "", "Hosur", "635126", 33);
        Book.Form withShip = new Book.Form(f.supplyType(), f.docType(), f.number(), f.date(), f.party(), null, ship, "", f.refNumber(), f.refDate(), "", f.lines(), null);
        Document d = Fixtures.issue(b, withShip, TODAY);
        Map<String, Object> p = Irp.payload(d, b.applicability(d), b.params);
        assertEquals("DBN", m(p.get("DocDtls")).get("Typ"));
        Map<String, Object> prec = m(l(m(p.get("RefDtls")).get("PrecDocDtls")).get(0));
        assertEquals("OLD/9", prec.get("InvNo"));
        assertEquals("02/11/2026", prec.get("InvDt"));
        assertEquals("URP", m(p.get("ShipDtls")).get("Gstin"));
        assertEquals("33", m(p.get("ShipDtls")).get("Stcd"));
    }

    @Test
    void documentsThatDoNotGoToTheIrpGetNoFile() {
        Book small = Fixtures.book(1_00_00_000L, null);
        Document d = Fixtures.issue(small, sale("INV/1", TODAY, KA_BUYER, goods("82077010", "1", "NOS", "100", "0", "18")), TODAY);
        assertThrows(IllegalStateException.class, () -> Irp.payload(d, small.applicability(d), small.params));
        Book unknown = Fixtures.book(null, null);
        Document u = Fixtures.issue(unknown, sale("INV/1", TODAY, KA_BUYER, goods("82077010", "1", "NOS", "100", "0", "18")), TODAY);
        assertThrows(IllegalStateException.class, () -> Irp.payload(u, unknown.applicability(u), unknown.params));
    }

    /** The tool never mints an IRN: nothing it writes before a reply holds a 64-character hex run. */
    @Test
    void noIrnOfTheToolsOwnMaking() {
        Book b = Fixtures.inNet();
        Document d = Fixtures.issue(b, sale("INV/1", TODAY, KA_BUYER, goods("82077010", "1", "NOS", "100", "0", "18")), TODAY);
        Pattern hex = Pattern.compile("[0-9a-fA-F]{64}");
        assertFalse(hex.matcher(Json.write(Irp.payload(d, b.applicability(d), b.params))).find());
        String pdf = new String(InvoicePdf.render(d, b.status(d), b.applicability(d)), java.nio.charset.StandardCharsets.ISO_8859_1);
        assertFalse(hex.matcher(pdf).find());
        assertTrue(Irp.NOTICE.contains("own working layout"));
    }
}
