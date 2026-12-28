package openmsme.einv.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Clock;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import openmsme.einv.domain.Fixtures;
import openmsme.einv.domain.Json;

/** The API end to end on a real loopback server, as the interface uses it. */
class ServerTest {

    @TempDir
    Path dir;
    Server server;
    String base;
    final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void start() throws IOException {
        Clock clock = Clock.fixed(Fixtures.NOW.atZone(ZoneId.of("Asia/Kolkata")).toInstant(), ZoneId.of("UTC"));
        server = new Server(Store.open(dir.resolve("d.json")), clock, new InetSocketAddress("127.0.0.1", 0));
        server.start();
        base = "http://127.0.0.1:" + server.address().getPort();
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    private HttpResponse<String> call(String method, String path, String body, String origin) throws Exception {
        HttpRequest.Builder r = HttpRequest.newBuilder(URI.create(base + path))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (origin != null) {
            r.header("Origin", origin);
        }
        return http.send(r.build(), HttpResponse.BodyHandlers.ofString());
    }

    private Map<String, Object> ok(String method, String path, String body) throws Exception {
        HttpResponse<String> r = call(method, path, body, base);
        assertEquals(200, r.statusCode(), r.body());
        return Json.parseObject(r.body());
    }

    private static final String SETTINGS = "{\"gstin\":\"" + Fixtures.BIZ + "\",\"legalName\":\"Suvarna Precision Tools Pvt Ltd\",\"addr1\":\"12 Industrial Estate\",\"loc\":\"Peenya\",\"pin\":\"560058\","
            + "\"highestTurnover\":\"6,20,00,000\",\"aato\":\"5,80,00,000\",\"irpKeyPem\":\"\"}";

    private static final String SALE = "{\"supplyType\":\"B2B\",\"docType\":\"INV\",\"number\":\"INV/1\",\"date\":\"2026-12-28\",\"pageToday\":\"2026-12-28\","
            + "\"party\":{\"gstin\":\"" + Fixtures.MH_BUYER + "\",\"legalName\":\"Deccan Auto Components Ltd\",\"addr1\":\"Plot 4, MIDC\",\"loc\":\"Pune\",\"pin\":\"411019\"},"
            + "\"lines\":[{\"description\":\"Carbide end mill 10 mm\",\"service\":\"N\",\"hsn\":\"82077010\",\"qty\":\"10\",\"unit\":\"NOS\",\"price\":\"1,234.50\",\"discount\":\"345\",\"rate\":\"18\"}]}";

    @Test
    void aWholeInvoiceFromSettingsToPdfWithTheIrn() throws Exception {
        assertTrue(call("GET", "/", null, null).body().contains("e-Invoice"));
        ok("PUT", "/api/settings", SETTINGS);
        assertEquals("INV/1", ok("GET", "/api/suggest?series=INV&date=2026-12-28", null).get("number"));
        Map<String, Object> pre = ok("POST", "/api/preview", SALE);
        assertEquals(true, pre.get("ok"), pre.toString());
        assertEquals("14,160.00", ((Map<?, ?>) pre.get("totals")).get("total"));
        Map<String, Object> doc = ok("POST", "/api/issue", SALE);
        assertEquals("IRN_NEEDED", doc.get("status"));
        assertEquals(409, call("POST", "/api/issue", SALE, base).statusCode(), "the same number twice");
        HttpResponse<String> file = call("GET", "/api/irp.json?id=1", null, null);
        assertEquals(200, file.statusCode());
        assertTrue(file.body().contains("\"TotInvVal\": 14160.00"), file.body());
        assertTrue(file.headers().firstValue("Content-Disposition").orElse("").contains("irp-e-invoice-INV_1.json"));
        HttpResponse<byte[]> pdf = http.send(HttpRequest.newBuilder(URI.create(base + "/api/pdf?id=1")).build(), HttpResponse.BodyHandlers.ofByteArray());
        assertEquals("application/pdf", pdf.headers().firstValue("Content-Type").orElse(""));
        assertTrue(new String(pdf.body(), java.nio.charset.StandardCharsets.ISO_8859_1).contains("NOT VALID AS AN INVOICE"));
        Map<String, Object> qr = new LinkedHashMap<>();
        qr.put("SellerGstin", Fixtures.BIZ);
        qr.put("BuyerGstin", Fixtures.MH_BUYER);
        qr.put("DocNo", "INV/1");
        qr.put("DocTyp", "INV");
        qr.put("DocDt", "28/12/2026");
        qr.put("TotInvVal", new BigDecimal("14160"));
        qr.put("ItemCnt", 1);
        qr.put("MainHsnCode", "82077010");
        qr.put("Irn", Fixtures.IRN);
        String reply = Fixtures.reply(Fixtures.jwt(qr, Fixtures.KEY.getPrivate()), "2026-12-28 10:45:00");
        Map<String, Object> after = ok("POST", "/api/irn?id=1", Json.write(Map.of("reply", reply)));
        assertEquals("IRN", after.get("status"));
        String withIrn = new String(http.send(HttpRequest.newBuilder(URI.create(base + "/api/pdf?id=1")).build(),
                HttpResponse.BodyHandlers.ofByteArray()).body(), java.nio.charset.StandardCharsets.ISO_8859_1);
        assertTrue(withIrn.contains(Fixtures.IRN.substring(0, 32)));
        assertEquals(409, call("GET", "/api/irp.json?id=1", null, null).statusCode());
        assertEquals("INV/2", ok("GET", "/api/suggest?series=INV&date=2026-12-28", null).get("number"));
    }

    @Test
    void junkIsRefusedWithAnAnswer() throws Exception {
        ok("PUT", "/api/settings", SETTINGS);
        HttpResponse<String> comma = call("POST", "/api/preview", SALE.replace("1,234.50", "1,5"), base);
        assertEquals(200, comma.statusCode(), "a half-typed form previews as a finding");
        assertTrue(comma.body().contains("'1,5' is not a number"), comma.body());
        assertTrue(comma.body().contains("\"ok\":false"), comma.body());
        assertEquals(400, call("POST", "/api/issue", SALE.replace("1,234.50", "1,5"), base).statusCode());
        HttpResponse<String> huge = call("POST", "/api/issue", SALE.replace("\"qty\":\"10\"", "\"qty\":\"9999999999999\"").replace("1,234.50", "9999999999999"), base);
        assertEquals(400, huge.statusCode(), huge.body());
        assertEquals(400, call("POST", "/api/issue", SALE.replace("\"service\":\"N\"", "\"service\":\"maybe\""), base).statusCode());
        assertEquals(400, call("POST", "/api/issue", SALE.replace("\"B2B\"", "\"EXPWP\""), base).statusCode());
        assertEquals(400, call("PUT", "/api/settings", SETTINGS.replace("6,20,00,000", "6,2,00,000"), base).statusCode());
    }

    @Test
    void crossOriginWritesAreRefused() throws Exception {
        assertEquals(403, call("PUT", "/api/settings", SETTINGS, "http://evil.example").statusCode());
        assertEquals(400, call("GET", "/api/doc?id=x", null, null).statusCode());
        assertEquals(404, call("GET", "/../pom.xml", null, null).statusCode());
        assertEquals(400, call("GET", "/api/suggest?series=XYZ", null, null).statusCode());
    }
}
