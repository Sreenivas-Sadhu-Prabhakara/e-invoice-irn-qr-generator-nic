package openmsme.einv.domain;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import openmsme.einv.domain.Model.Document;
import openmsme.einv.domain.Model.Party;
import openmsme.einv.domain.Model.Settings;

/** Made-up test data: every name, GSTIN and figure here is invented. */
public final class Fixtures {

    private Fixtures() {
    }

    public static final LocalDate TODAY = LocalDate.of(2026, 12, 28);
    public static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 28, 11, 0, 0);

    /** Appends the correct check character to fourteen characters. */
    public static String gstin(String first14) {
        for (char c : "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ".toCharArray()) {
            if (Gstin.checksumOk(first14 + c)) {
                return first14 + c;
            }
        }
        throw new AssertionError();
    }

    public static final String BIZ = gstin("29AAJCS1234K1Z");
    public static final String KA_BUYER = gstin("29AABCM5678Q1Z");
    public static final String MH_BUYER = gstin("27AACCT9012R1Z");

    public static Party party(String gstin, String name, int state) {
        return new Party(gstin, name, "", "12 Industrial Estate", "", "Peenya", "560058", state);
    }

    /** A Karnataka business; turnover and AATO in rupees, null = not entered. */
    public static Book book(Long highestRupees, Long aatoRupees) {
        Book b = new Book();
        b.saveSettings(new Settings(party(BIZ, "Suvarna Precision Tools Pvt Ltd", 0),
                highestRupees == null ? null : highestRupees * 100, aatoRupees == null ? null : aatoRupees * 100, ""));
        return b;
    }

    /** Above the e-invoice threshold, AATO below Rs 10 crore. */
    public static Book inNet() {
        return book(6_00_00_000L, 5_50_00_000L);
    }

    public static Book.LineIn goods(String hsn, String qty, String unit, String price, String discount, String rate) {
        return new Book.LineIn("Carbide end mill 10 mm", false, hsn, Money.parseQty(qty, "q"), unit,
                Money.parseRupees(price, "p"), Money.parseRupees(discount, "d"), Money.parseRate(rate, "r"));
    }

    public static Book.LineIn service(String sac, String qty, String price, String rate) {
        return new Book.LineIn("Software licence support, December", true, sac, Money.parseQty(qty, "q"), "",
                Money.parseRupees(price, "p"), 0, Money.parseRate(rate, "r"));
    }

    public static Book.Form sale(String number, LocalDate date, String buyerGstin, Book.LineIn... lines) {
        return new Book.Form("B2B", "INV", number, date, party(buyerGstin, "Deccan Auto Components Ltd", 0), null, null, "",
                "", null, "", List.of(lines), null);
    }

    public static Book.Form note(String type, String number, LocalDate date, String buyerGstin, String ref, LocalDate refDate, Book.LineIn... lines) {
        return new Book.Form("B2B", type, number, date, party(buyerGstin, "Deccan Auto Components Ltd", 0), null, null, "",
                ref, refDate, "", List.of(lines), null);
    }

    public static Book.Form selfDomestic(String number, LocalDate date, int supplierState, Book.LineIn... lines) {
        return new Book.Form("RCMDOM", "INV", number, date, new Party("", "Ramesh Scrap Traders", "", "4 Old Market", "", "Hosur", "635109", supplierState),
                null, null, "", "", null, "", List.of(lines), null);
    }

    public static Book.Form selfImport(String number, LocalDate date, String country, Book.LineIn... lines) {
        return new Book.Form("RCMIMP", "INV", number, date, new Party("", "Cloudwise Software Inc", "", "500 Market Street", "", "San Francisco", "", 0),
                null, null, country, "", null, "", List.of(lines), null);
    }

    public static Document issue(Book b, Book.Form f, LocalDate today) {
        Book.Computed c = b.compute(f, today);
        if (!c.ok()) {
            throw new AssertionError(c.issues().toString());
        }
        return b.issue(c, today.atTime(10, 0));
    }

    // ---------- a made-up IRP reply, signed with a test key

    public static final KeyPair KEY;

    static {
        try {
            KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
            g.initialize(2048);
            KEY = g.generateKeyPair();
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    public static String pem() {
        return "-----BEGIN PUBLIC KEY-----\n" + Base64.getMimeEncoder().encodeToString(KEY.getPublic().getEncoded()) + "\n-----END PUBLIC KEY-----";
    }

    public static final String IRN = "b".repeat(32) + "0123456789abcdef0123456789abcdef";

    /** The QR fields the IRP would certify for this document; override entries to fake a mismatch. */
    public static Map<String, Object> qrFields(Document d) {
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("SellerGstin", Irp.gstin(d.seller()));
        q.put("BuyerGstin", Irp.gstin(d.buyer()));
        q.put("DocNo", d.number());
        q.put("DocTyp", d.docType());
        q.put("DocDt", Irp.date(d.date()));
        q.put("TotInvVal", Money.decimal(d.total()));
        q.put("ItemCnt", d.lines().size());
        q.put("MainHsnCode", Signed.mainHsns(d).get(0));
        q.put("Irn", IRN);
        q.put("IrnDt", "2026-12-28 10:30:00");
        return q;
    }

    public static String jwt(Map<String, Object> qr, PrivateKey key) {
        try {
            Base64.Encoder e = Base64.getUrlEncoder().withoutPadding();
            String head = e.encodeToString("{\"alg\":\"RS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("data", Json.write(qr));
            body.put("iss", "NIC");
            String payload = e.encodeToString(Json.write(body).getBytes(StandardCharsets.UTF_8));
            Signature s = Signature.getInstance("SHA256withRSA");
            s.initSign(key);
            s.update((head + "." + payload).getBytes(StandardCharsets.US_ASCII));
            return head + "." + payload + "." + e.encodeToString(s.sign());
        } catch (Exception ex) {
            throw new RuntimeException(ex);
        }
    }

    /** A reply wrapped the way a GSP might wrap it. */
    public static String reply(String signedQr, String ackDt) {
        Map<String, Object> inner = new LinkedHashMap<>();
        inner.put("AckNo", new java.math.BigDecimal("112610012345678"));
        inner.put("AckDt", ackDt);
        inner.put("Irn", IRN);
        inner.put("SignedInvoice", "x.y.z");
        inner.put("SignedQRCode", signedQr);
        inner.put("Status", "ACT");
        return Json.write(Map.of("Status", "1", "Data", Json.write(inner)));
    }

    public static String replyFor(Document d, String ackDt) {
        return reply(jwt(qrFields(d), KEY.getPrivate()), ackDt);
    }
}
