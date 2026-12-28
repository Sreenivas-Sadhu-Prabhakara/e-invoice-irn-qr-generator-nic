package openmsme.einv.domain;

import static openmsme.einv.domain.Fixtures.KA_BUYER;
import static openmsme.einv.domain.Fixtures.NOW;
import static openmsme.einv.domain.Fixtures.TODAY;
import static openmsme.einv.domain.Fixtures.goods;
import static openmsme.einv.domain.Fixtures.sale;
import static openmsme.einv.domain.Fixtures.service;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.security.KeyPairGenerator;
import java.time.LocalDate;
import java.util.Base64;
import java.util.Map;

import org.junit.jupiter.api.Test;

import openmsme.einv.domain.Model.Document;
import openmsme.einv.domain.Model.Settings;

/** Risk: an IRN attached to the wrong invoice, or a reply that was altered or made up. */
class SignedTest {

    private static Book bookWithInvoice() {
        Book b = Fixtures.inNet();
        Fixtures.issue(b, sale("INV/7", TODAY, KA_BUYER, goods("82077010", "10", "NOS", "1234.50", "345", "18"),
                goods("82079090", "1", "NOS", "500", "0", "18")), TODAY);
        return b;
    }

    @Test
    void aMatchingReplyIsRecordedOnceAndTheSignatureIsMarkedNotChecked() {
        Book b = bookWithInvoice();
        Document d = b.doc(1);
        String reply = Fixtures.replyFor(d, "2026-12-28 10:30:00");
        b.recordIrn(1, reply, NOW);
        assertEquals("IRN", b.status(d));
        assertEquals(Fixtures.IRN, d.irn().irn());
        assertFalse(d.irn().signatureVerified());
        assertThrows(IllegalStateException.class, () -> b.recordIrn(1, reply, NOW));
    }

    @Test
    void aReplyForAnotherDocumentIsRefusedAndNamesTheField() {
        for (String[] change : new String[][] {{"TotInvVal", "15340.01"}, {"DocNo", "INV/8"}, {"BuyerGstin", Fixtures.MH_BUYER},
            {"DocDt", "27/12/2026"}, {"ItemCnt", "1"}, {"Irn", "c".repeat(64)}, {"MainHsnCode", "99999999"}, {"DocTyp", "CRN"}}) {
            Book b = bookWithInvoice();
            Document d = b.doc(1);
            Map<String, Object> q = Fixtures.qrFields(d);
            q.put(change[0], change[0].equals("TotInvVal") ? new BigDecimal(change[1]) : change[1]);
            IllegalStateException e = assertThrows(IllegalStateException.class,
                    () -> b.recordIrn(1, Fixtures.reply(Fixtures.jwt(q, Fixtures.KEY.getPrivate()), "2026-12-28 10:30:00"), NOW), change[0]);
            assertTrue(e.getMessage().contains(change[0]), e.getMessage());
            assertNull(d.irn());
        }
    }

    @Test
    void anAcknowledgementInTheFutureOrBeforeTheDocumentIsRefused() {
        Book b = bookWithInvoice();
        Document d = b.doc(1);
        assertTrue(assertThrows(IllegalStateException.class, () -> b.recordIrn(1, Fixtures.replyFor(d, "2026-12-29 10:30:00"), NOW))
                .getMessage().contains("future"));
        assertThrows(IllegalStateException.class, () -> b.recordIrn(1, Fixtures.replyFor(d, "2026-12-27 10:30:00"), NOW));
        assertThrows(IllegalArgumentException.class, () -> b.recordIrn(1, Fixtures.replyFor(d, "28-12-2026 10:30"), NOW));
    }

    @Test
    void withTheKeyOnFileTheSignatureIsCheckedAndAForgeryIsRefused() throws Exception {
        Book b = bookWithInvoice();
        b.saveSettings(new Settings(b.settings.business(), b.settings.highestTurnover(), b.settings.aato(), Fixtures.pem()));
        Document d = b.doc(1);
        String good = Fixtures.jwt(Fixtures.qrFields(d), Fixtures.KEY.getPrivate());
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        String forged = Fixtures.jwt(Fixtures.qrFields(d), g.generateKeyPair().getPrivate());
        assertThrows(IllegalStateException.class, () -> b.recordIrn(1, Fixtures.reply(forged, "2026-12-28 10:30:00"), NOW));
        String[] p = good.split("\\.");
        String other = Base64.getUrlEncoder().withoutPadding().encodeToString(new String(Base64.getUrlDecoder().decode(p[1])).replace("NIC", "NIX").getBytes());
        assertThrows(IllegalStateException.class, () -> b.recordIrn(1, Fixtures.reply(p[0] + "." + other + "." + p[2], "2026-12-28 10:30:00"), NOW));
        b.recordIrn(1, Fixtures.reply(good, "2026-12-28 10:30:00"), NOW);
        assertTrue(d.irn().signatureVerified());
    }

    @Test
    void repliesThatAreNotRepliesAreRefusedLoudly() {
        assertThrows(IllegalArgumentException.class, () -> Signed.parseResponse("not json"));
        assertThrows(IllegalArgumentException.class, () -> Signed.parseResponse("{\"Status\":\"0\",\"ErrorDetails\":[{\"ErrorCode\":\"2150\"}]}"));
        assertThrows(IllegalArgumentException.class, () -> Signed.parseResponse("{\"Irn\":\"abc\",\"AckNo\":\"1\"}"));
        assertThrows(IllegalArgumentException.class, () -> Signed.decodeQr("only.two"));
    }

    @Test
    void aSelfInvoiceReplyCarriesUrpAsTheSeller() {
        Book b = Fixtures.inNet();
        LocalDate jan = LocalDate.of(2027, 1, 4);
        Fixtures.issue(b, Fixtures.selfImport("SI/1", jan, "US", service("997331", "1", "84000", "18")), jan);
        Document d = b.doc(1);
        Map<String, Object> q = Fixtures.qrFields(d);
        assertEquals("URP", q.get("SellerGstin"));
        b.recordIrn(1, Fixtures.reply(Fixtures.jwt(q, Fixtures.KEY.getPrivate()), "2027-01-04 12:00:00"), jan.atTime(12, 5));
        assertEquals("IRN", b.status(d));
    }

    @Test
    void cancellationOnlyInsideTheWindowAndNeverOverALiveNote() {
        Book b = bookWithInvoice();
        Document d = b.doc(1);
        b.recordIrn(1, Fixtures.replyFor(d, "2026-12-28 10:30:00"), NOW);
        Fixtures.issue(b, Fixtures.note("CRN", "CN/1", TODAY, KA_BUYER, "INV/7", TODAY, goods("82077010", "1", "NOS", "10", "0", "18")), TODAY);
        assertThrows(IllegalStateException.class, () -> b.recordCancel(1, "3", "order cancelled", NOW));
        b.recordVoid(2, "raised by mistake", NOW);
        assertThrows(IllegalStateException.class, () -> b.recordCancel(1, "2", "typo", NOW.plusHours(24)), "24 hours 30 minutes after");
        assertThrows(IllegalArgumentException.class, () -> b.recordCancel(1, "9", "typo", NOW));
        b.recordCancel(1, "2", "typo in price", NOW);
        assertEquals("CANCELLED", b.status(d));
        assertThrows(IllegalStateException.class, () -> Irp.payload(d, b.applicability(d), b.params));
    }
}
