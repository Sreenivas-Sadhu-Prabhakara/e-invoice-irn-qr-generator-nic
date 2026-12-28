package openmsme.einv.app;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import openmsme.einv.domain.Book;
import openmsme.einv.domain.Gstin;
import openmsme.einv.domain.InvoicePdf;
import openmsme.einv.domain.Irp;
import openmsme.einv.domain.Json;
import openmsme.einv.domain.Model;
import openmsme.einv.domain.Model.Applicability;
import openmsme.einv.domain.Model.Document;
import openmsme.einv.domain.Model.Event;
import openmsme.einv.domain.Model.Issue;
import openmsme.einv.domain.Model.Line;
import openmsme.einv.domain.Model.Params;
import openmsme.einv.domain.Model.Party;
import openmsme.einv.domain.Model.Settings;
import openmsme.einv.domain.Money;

/**
 * The local web interface and its JSON API, on the JDK's built-in HTTP server. Same-origin only; no outbound
 * request of any kind. Dates and times are India Standard Time.
 */
final class Server {

    private static final int MAX_BODY = 1 << 20;
    static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private final Store store;
    private final Clock clock;
    private final HttpServer http;

    Server(Store store, Clock clock, InetSocketAddress addr) throws IOException {
        this.store = store;
        this.clock = clock.withZone(IST);
        this.http = HttpServer.create(addr, 0);
        http.createContext("/api/", this::api);
        http.createContext("/", this::asset);
    }

    void start() {
        http.start();
    }

    void stop() {
        http.stop(0);
    }

    InetSocketAddress address() {
        return http.getAddress();
    }

    private LocalDate today() {
        return LocalDate.now(clock);
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock).withNano(0);
    }

    // ---------- static files

    private static final Map<String, String> TYPES = Map.of(
            "html", "text/html; charset=utf-8", "css", "text/css; charset=utf-8",
            "js", "text/javascript; charset=utf-8", "svg", "image/svg+xml");

    private void asset(HttpExchange ex) throws IOException {
        try (ex) {
            if (!"GET".equals(ex.getRequestMethod()) && !"HEAD".equals(ex.getRequestMethod())) {
                send(ex, 405, "text/plain; charset=utf-8", "method not allowed");
                return;
            }
            String p = ex.getRequestURI().getPath();
            if (p.equals("/")) {
                p = "/index.html";
            }
            if (p.contains("..") || p.contains("\\") || !p.matches("/[A-Za-z0-9_./-]+")) {
                send(ex, 404, "text/plain; charset=utf-8", "not found");
                return;
            }
            String type = TYPES.get(p.substring(p.lastIndexOf('.') + 1));
            try (InputStream in = Server.class.getResourceAsStream("/web" + p)) {
                if (in == null || type == null) {
                    send(ex, 404, "text/plain; charset=utf-8", "not found");
                    return;
                }
                send(ex, 200, type, in.readAllBytes());
            }
        }
    }

    // ---------- API

    private void api(HttpExchange ex) throws IOException {
        try (ex) {
            String method = ex.getRequestMethod();
            String path = ex.getRequestURI().getPath();
            Map<String, String> q = query(ex.getRequestURI().getRawQuery());
            try {
                if (!"GET".equals(method) && !sameOrigin(ex)) {
                    sendError(ex, 403, "cross-origin request refused");
                    return;
                }
                route(ex, method + " " + path, q);
            } catch (IllegalArgumentException e) {
                sendError(ex, 400, e.getMessage());
            } catch (ArithmeticException e) {
                sendError(ex, 400, "a quantity, price or total is too large to work out");
            } catch (IllegalStateException e) {
                sendError(ex, 409, e.getMessage());
            } catch (IOException e) {
                sendError(ex, 500, "could not save the data file: " + e.getMessage());
            }
        }
    }

    private void route(HttpExchange ex, String key, Map<String, String> q) throws IOException {
        switch (key) {
            case "GET /api/state" -> sendJson(ex, 200, store.read(this::state));
            case "PUT /api/settings" -> {
                Map<String, Object> b = body(ex);
                Settings s = new Settings(Codec.party(b), optRupees(b, "highestTurnover", "highest turnover"),
                        optRupees(b, "aato", "AATO"), Codec.str(b, "irpKeyPem"));
                store.update(book -> book.saveSettings(s));
                sendJson(ex, 200, Map.of("ok", true));
            }
            case "PUT /api/params" -> {
                Map<String, Object> b = body(ex);
                Params p = new Params(Money.parseRupees(Codec.str(b, "eInvoiceThreshold"), "e-invoice threshold"),
                        Codec.date(b, "thresholdFrom"), Money.parseRupees(Codec.str(b, "reportingAato"), "reporting AATO"),
                        Codec.integer(b, "reportingDays", 0), Codec.integer(b, "cancelHours", 0), Codec.date(b, "schema12From"),
                        Codec.date(b, "rcmVoluntaryFrom"), Codec.date(b, "rcmIrnFrom"));
                store.update(book -> book.saveParams(p));
                sendJson(ex, 200, Map.of("ok", true));
            }
            case "GET /api/suggest" -> {
                LocalDate d = Codec.optDate(new HashMap<>(q), "date");
                String series = q.getOrDefault("series", "INV");
                if (!List.of("INV", "CRN", "DBN", "SELF").contains(series)) {
                    throw new IllegalArgumentException("unknown series " + series);
                }
                sendJson(ex, 200, Map.of("number", store.read(book -> book.suggestNumber(series, d == null ? today() : d))));
            }
            case "POST /api/preview" -> {
                Map<String, Object> b = body(ex);
                Map<String, Object> out;
                try {
                    out = store.read(book -> computed(book.compute(form(b), today())));
                } catch (IllegalArgumentException | ArithmeticException e) {
                    // a half-typed form is normal while typing: answer it as a finding, not a failed request
                    String msg = e instanceof ArithmeticException ? "a quantity, price or total is too large to work out" : e.getMessage();
                    out = Map.of("ok", false, "lines", List.of(), "issues", List.of(Map.of("level", "error", "text", msg)),
                            "applicability", Map.of("status", "UNKNOWN", "reason", "Finish the form to see whether this needs an IRN."));
                }
                sendJson(ex, 200, out);
            }
            case "POST /api/issue" -> {
                Map<String, Object> b = body(ex);
                int id = store.write(book -> book.issue(book.compute(form(b), today()), now()).id());
                sendJson(ex, 200, store.read(book -> docView(book, book.doc(id))));
            }
            case "GET /api/doc" -> sendJson(ex, 200, store.read(book -> docView(book, book.doc(docId(q)))));
            case "GET /api/irp.json" -> {
                Document[] hold = new Document[1];
                String json = store.read(book -> {
                    Document d = book.doc(docId(q));
                    hold[0] = d;
                    Issue w = book.reportingWindow(d.date(), today());
                    if (w != null && w.level().equals("error")) {
                        throw new IllegalStateException(w.text());
                    }
                    return Json.pretty(Irp.payload(d, book.applicability(d), book.params));
                });
                ex.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"irp-" + fileName(hold[0]) + ".json\"");
                send(ex, 200, "application/json; charset=utf-8", json);
            }
            case "POST /api/irn" -> {
                Map<String, Object> b = body(ex);
                int id = docId(q);
                store.update(book -> book.recordIrn(id, Codec.str(b, "reply"), now()));
                sendJson(ex, 200, store.read(book -> docView(book, book.doc(id))));
            }
            case "POST /api/cancel" -> {
                Map<String, Object> b = body(ex);
                int id = docId(q);
                store.update(book -> book.recordCancel(id, Codec.str(b, "reason"), Codec.str(b, "remark"), now()));
                sendJson(ex, 200, store.read(book -> docView(book, book.doc(id))));
            }
            case "POST /api/void" -> {
                Map<String, Object> b = body(ex);
                int id = docId(q);
                store.update(book -> book.recordVoid(id, Codec.str(b, "remark"), now()));
                sendJson(ex, 200, store.read(book -> docView(book, book.doc(id))));
            }
            case "GET /api/pdf" -> {
                Document[] hold = new Document[1];
                byte[] pdf = store.read(book -> {
                    Document d = book.doc(docId(q));
                    hold[0] = d;
                    return InvoicePdf.render(d, book.status(d), book.applicability(d));
                });
                ex.getResponseHeaders().set("Content-Disposition", "inline; filename=\"" + fileName(hold[0]) + ".pdf\"");
                send(ex, 200, "application/pdf", pdf);
            }
            default -> sendError(ex, 404, "no such endpoint: " + key);
        }
    }

    /** File names carry the document number only: no GSTIN, no party name. */
    private static String fileName(Document d) {
        return "e-invoice-" + d.number().replaceAll("[^A-Za-z0-9]", "_");
    }

    // ---------- requests

    private static Long optRupees(Map<String, Object> b, String k, String what) {
        String s = Codec.str(b, k);
        return s.isBlank() ? null : Money.parseRupees(s, what);
    }

    private static int docId(Map<String, String> q) {
        try {
            return Integer.parseInt(q.getOrDefault("id", "").trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("which document? (id)");
        }
    }

    private static Book.Form form(Map<String, Object> b) {
        List<Book.LineIn> lines = new ArrayList<>();
        int n = 1;
        for (Object o : Codec.list(b, "lines")) {
            Map<String, Object> l = Codec.cast(o);
            String what = "line " + n++;
            String disc = Codec.str(l, "discount");
            String service = Codec.str(l, "service");
            if (!service.equals("Y") && !service.equals("N")) {
                throw new IllegalArgumentException(what + ": say whether it is goods or a service");
            }
            String rate = Codec.str(l, "rate");
            if (rate.isBlank()) {
                throw new IllegalArgumentException(what + ": choose the GST rate");
            }
            lines.add(new Book.LineIn(Codec.str(l, "description"), service.equals("Y"), Codec.str(l, "hsn"),
                    Money.parseQty(Codec.str(l, "qty"), what + " quantity"), Codec.str(l, "unit"),
                    Money.parseRupees(Codec.str(l, "price"), what + " price"),
                    disc.isBlank() ? 0 : Money.parseRupees(disc, what + " discount"), Money.parseRate(rate, what + " GST rate")));
        }
        int pos = Codec.integer(b, "pos", 0);
        Object ship = b.get("shipTo");
        return new Book.Form(Codec.str(b, "supplyType"), Codec.str(b, "docType"), Codec.str(b, "number"),
                Codec.optDate(b, "date"), b.get("party") == null ? null : Codec.party(Codec.obj(b, "party")),
                pos > 0 ? pos : null, ship == null ? null : Codec.party(Codec.cast(ship)), Codec.str(b, "country"),
                Codec.str(b, "refNumber"), Codec.optDate(b, "refDate"), Codec.str(b, "note"), lines,
                Codec.optDate(b, "pageToday"));
    }

    // ---------- views

    private Map<String, Object> state(Book book) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("today", today().toString());
        m.put("dataFile", store.path().toString());
        Settings s = book.settings;
        Map<String, Object> st = Codec.party(s.business());
        st.put("highestTurnover", s.highestTurnover() == null ? "" : Money.decimal(s.highestTurnover()).toPlainString());
        st.put("aato", s.aato() == null ? "" : Money.decimal(s.aato()).toPlainString());
        st.put("irpKeyPem", s.irpKeyPem());
        st.put("complete", book.settingsComplete());
        m.put("settings", st);
        Params p = book.params;
        Map<String, Object> pm = new LinkedHashMap<>();
        pm.put("eInvoiceThreshold", Money.decimal(p.eInvoiceThreshold()).toPlainString());
        pm.put("thresholdFrom", p.thresholdFrom().toString());
        pm.put("reportingAato", Money.decimal(p.reportingAato()).toPlainString());
        pm.put("reportingDays", p.reportingDays());
        pm.put("cancelHours", p.cancelHours());
        pm.put("schema12From", p.schema12From().toString());
        pm.put("rcmVoluntaryFrom", p.rcmVoluntaryFrom().toString());
        pm.put("rcmIrnFrom", p.rcmIrnFrom().toString());
        pm.put("isDefault", p.equals(Params.defaults()));
        m.put("params", pm);
        m.put("units", Model.UNITS);
        m.put("rates", Model.RATES.stream().map(Money::rate).toList());
        List<Object> states = new ArrayList<>();
        Gstin.STATES.forEach((k, v) -> states.add(Map.of("code", k, "name", v)));
        m.put("states", states);
        List<Object> docs = new ArrayList<>();
        for (int i = book.docs.size() - 1; i >= 0; i--) {
            docs.add(docSummary(book, book.docs.get(i)));
        }
        m.put("docs", docs);
        // earlier counterparties, newest first, for "fill from an earlier document"
        Map<String, Object> parties = new LinkedHashMap<>();
        for (int i = book.docs.size() - 1; i >= 0; i--) {
            Document d = book.docs.get(i);
            Party o = d.selfInvoice() ? d.seller() : d.buyer();
            String k = d.supplyType() + "|" + (o.registered() ? o.gstin() : o.legalName().toUpperCase());
            if (!parties.containsKey(k)) {
                Map<String, Object> pp = Codec.party(o);
                pp.put("supplyType", d.supplyType());
                pp.put("country", d.country());
                parties.put(k, pp);
            }
        }
        m.put("parties", new ArrayList<>(parties.values()));
        List<Object> reasons = new ArrayList<>();
        new TreeMap<>(Book.CANCEL_REASONS).forEach((k, v) -> reasons.add(Map.of("code", k, "label", v)));
        m.put("cancelReasons", reasons);
        m.put("layoutNotice", Irp.NOTICE);
        return m;
    }

    private Map<String, Object> docSummary(Book book, Document d) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", d.id());
        m.put("number", d.number());
        m.put("supplyType", d.supplyType());
        m.put("docType", d.docType());
        m.put("kind", d.kindLabel());
        m.put("date", d.date().toString());
        Party o = d.selfInvoice() ? d.seller() : d.buyer();
        m.put("party", o.legalName());
        m.put("partyGstin", o.registered() ? o.gstin() : "none");
        m.put("total", Money.inr(d.total()));
        m.put("status", book.status(d));
        m.put("refNumber", d.refNumber());
        return m;
    }

    private Map<String, Object> docView(Book book, Document d) {
        Map<String, Object> m = docSummary(book, d);
        Applicability app = book.applicability(d);
        m.put("applicability", Map.of("status", app.status(), "reason", app.reason()));
        m.put("recordedAt", d.recordedAt());
        m.put("seller", Codec.party(d.seller()));
        m.put("buyer", Codec.party(d.buyer()));
        m.put("pos", Gstin.STATES.getOrDefault(d.pos(), "?") + " (" + String.format("%02d", d.pos()) + ")");
        m.put("intra", d.intra());
        m.put("lines", lines(d.lines()));
        m.put("totals", totals(d.lines()));
        Issue w = d.irn() == null && !d.dead() && app.goesToIrp() ? book.reportingWindow(d.date(), today()) : null;
        m.put("window", w == null ? Map.of() : Map.of("level", w.level(), "text", w.text()));
        Event irn = d.irn();
        m.put("irn", irn == null ? Map.of() : Map.of("irn", irn.irn(), "ackNo", irn.ackNo(), "ackDt", irn.ackDt(),
                "signatureVerified", irn.signatureVerified(), "recordedAt", irn.at()));
        List<Object> events = new ArrayList<>();
        for (Event e : d.events()) {
            events.add(Map.of("type", e.type(), "at", e.at(), "reason", e.reason(), "remark", e.remark()));
        }
        m.put("events", events);
        m.put("irpFile", !d.dead() && irn == null && app.goesToIrp() && (w == null || !w.level().equals("error")));
        m.put("banner", InvoicePdf.banner(book.status(d)) == null ? "" : InvoicePdf.banner(book.status(d)));
        return m;
    }

    private static List<Object> lines(List<Line> lines) {
        List<Object> out = new ArrayList<>();
        for (Line l : lines) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("description", l.description());
            m.put("service", l.service());
            m.put("hsn", l.hsn());
            m.put("qty", Money.qty(l.qtyMilli()));
            m.put("unit", l.unit());
            m.put("price", Money.inr(l.pricePaise()));
            m.put("gross", Money.inr(l.gross()));
            m.put("discount", Money.inr(l.discount()));
            m.put("taxable", Money.inr(l.taxable()));
            m.put("rate", Money.rate(l.rateBp()));
            m.put("cgst", Money.inr(l.cgst()));
            m.put("sgst", Money.inr(l.sgst()));
            m.put("igst", Money.inr(l.igst()));
            m.put("total", Money.inr(l.total()));
            out.add(m);
        }
        return out;
    }

    private static Map<String, Object> totals(List<Line> lines) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("taxable", Money.inr(lines.stream().mapToLong(Line::taxable).sum()));
        m.put("cgst", Money.inr(lines.stream().mapToLong(Line::cgst).sum()));
        m.put("sgst", Money.inr(lines.stream().mapToLong(Line::sgst).sum()));
        m.put("igst", Money.inr(lines.stream().mapToLong(Line::igst).sum()));
        m.put("total", Money.inr(lines.stream().mapToLong(Line::total).sum()));
        return m;
    }

    private static Map<String, Object> computed(Book.Computed c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", c.ok());
        m.put("pos", c.pos());
        m.put("intra", !c.form().supplyType().equals("RCMIMP") && c.pos() == c.seller().state());
        m.put("lines", lines(c.lines()));
        m.put("totals", totals(c.lines()));
        m.put("applicability", Map.of("status", c.applicability().status(), "reason", c.applicability().reason()));
        List<Object> issues = new ArrayList<>();
        for (Issue i : c.issues()) {
            issues.add(Map.of("level", i.level(), "text", i.text()));
        }
        m.put("issues", issues);
        return m;
    }

    // ---------- plumbing

    // A page on another site could otherwise POST to this loopback port from the owner's browser.
    private static boolean sameOrigin(HttpExchange ex) {
        String origin = ex.getRequestHeaders().getFirst("Origin");
        String host = ex.getRequestHeaders().getFirst("Host");
        if (origin == null) {
            return true;
        }
        return host != null && (origin.equals("http://" + host) || origin.equals("https://" + host));
    }

    private static Map<String, Object> body(HttpExchange ex) throws IOException {
        try (InputStream in = ex.getRequestBody()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > MAX_BODY) {
                    throw new IllegalArgumentException("request body too large");
                }
            }
            String s = out.toString(StandardCharsets.UTF_8);
            return s.isBlank() ? new HashMap<>() : Json.parseObject(s);
        }
    }

    static Map<String, String> query(String raw) {
        Map<String, String> q = new HashMap<>();
        if (raw == null || raw.isEmpty()) {
            return q;
        }
        for (String part : raw.split("&")) {
            int eq = part.indexOf('=');
            String k = eq < 0 ? part : part.substring(0, eq);
            String v = eq < 0 ? "" : part.substring(eq + 1);
            q.put(URLDecoder.decode(k, StandardCharsets.UTF_8), URLDecoder.decode(v, StandardCharsets.UTF_8));
        }
        return q;
    }

    private static void sendJson(HttpExchange ex, int status, Object body) throws IOException {
        send(ex, status, "application/json; charset=utf-8", Json.write(body));
    }

    private static void sendError(HttpExchange ex, int status, String message) throws IOException {
        sendJson(ex, status, Map.of("error", message == null ? "error" : message));
    }

    private static void send(HttpExchange ex, int status, String type, String body) throws IOException {
        send(ex, status, type, body.getBytes(StandardCharsets.UTF_8));
    }

    private static void send(HttpExchange ex, int status, String type, byte[] body) throws IOException {
        var h = ex.getResponseHeaders();
        h.set("Content-Type", type);
        h.set("X-Content-Type-Options", "nosniff");
        h.set("Referrer-Policy", "no-referrer");
        h.set("Cache-Control", "no-store");
        h.set("X-Frame-Options", "DENY");
        boolean head = "HEAD".equals(ex.getRequestMethod());
        ex.sendResponseHeaders(status, head ? -1 : body.length);
        if (!head) {
            try (OutputStream out = ex.getResponseBody()) {
                out.write(body);
            }
        }
    }
}
