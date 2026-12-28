package openmsme.einv.domain;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import openmsme.einv.domain.Model.Applicability;
import openmsme.einv.domain.Model.Document;
import openmsme.einv.domain.Model.Event;
import openmsme.einv.domain.Model.Issue;
import openmsme.einv.domain.Model.Line;
import openmsme.einv.domain.Model.Params;
import openmsme.einv.domain.Model.Party;
import openmsme.einv.domain.Model.Settings;

/**
 * Everything the tool knows, and every rule it applies. The register is append-only: a document is never
 * edited or deleted once issued; an IRN, a cancellation or a void is a new event on it, and a correction is a
 * credit or debit note. The tool never makes an IRN or a signed QR: both come only from the IRP.
 */
public final class Book {

    public Settings settings = Settings.empty();
    public Params params = Params.defaults();
    public final List<Document> docs = new ArrayList<>();

    /** Notification 78/2020-Central Tax: above this aggregate turnover in the preceding year, at least 6-digit HSN. */
    public static final long HSN6_TURNOVER = 5_00_00_000_00L;

    /** GST rate rationalisation (Notification 9/2025-Central Tax (Rate)): 12% and 28% left most goods from this date. */
    public static final LocalDate RATIONALISATION = LocalDate.of(2025, 9, 22);

    public static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** A document number: up to 16 letters, digits, / and -, not starting with 0, / or - (Rule 46 and the IRP). */
    public static final String NUMBER = "[A-Za-z1-9][A-Za-z0-9/-]{0,15}";

    // ---------------------------------------------------------------- settings

    public void saveSettings(Settings s) {
        Party p = s.business();
        List<Issue> bad = new ArrayList<>();
        int st = gstinState(p.gstin(), "your GSTIN", bad);
        checkParty(p, "your business", bad);
        if (!bad.isEmpty()) {
            throw new IllegalArgumentException(bad.get(0).text());
        }
        if (s.highestTurnover() != null && s.aato() != null && s.aato() > s.highestTurnover()) {
            throw new IllegalArgumentException("last year's aggregate turnover (AATO) cannot be above the highest turnover of any year: the highest includes last year");
        }
        if (!s.irpKeyPem().isBlank()) {
            Signed.publicKey(s.irpKeyPem());
        }
        settings = new Settings(clean(p, Gstin.normalise(p.gstin()), st), s.highestTurnover(), s.aato(), s.irpKeyPem().trim());
    }

    public void saveParams(Params p) {
        if (p.eInvoiceThreshold() <= 0 || p.reportingAato() <= 0 || p.reportingDays() <= 0 || p.cancelHours() <= 0) {
            throw new IllegalArgumentException("thresholds, days and hours must be above zero");
        }
        if (p.thresholdFrom() == null || p.schema12From() == null || p.rcmVoluntaryFrom() == null || p.rcmIrnFrom() == null) {
            throw new IllegalArgumentException("every date must be filled in");
        }
        if (p.rcmIrnFrom().isBefore(p.rcmVoluntaryFrom())) {
            throw new IllegalArgumentException("the date self-invoices must have an IRN cannot be before the date the IRP first took them");
        }
        params = p;
    }

    public boolean settingsComplete() {
        return !settings.business().gstin().isEmpty();
    }

    private static Party clean(Party p, String gstin, int state) {
        return new Party(gstin, p.legalName().trim(), p.tradeName().trim(), p.addr1().trim(), p.addr2().trim(),
                p.loc().trim(), p.pin().trim(), state);
    }

    private static int gstinState(String raw, String what, List<Issue> issues) {
        if (Gstin.normalise(raw).isEmpty()) {
            issues.add(err("Enter " + what + "."));
            return 0;
        }
        try {
            return Gstin.state(raw);
        } catch (IllegalArgumentException e) {
            issues.add(err(cap(what) + ": " + e.getMessage() + "."));
            return 0;
        }
    }

    private static void checkParty(Party p, String who, List<Issue> issues) {
        int before = issues.size();
        if (p.legalName().trim().length() < 3 || p.legalName().trim().length() > 100) {
            issues.add(err("The legal name of " + who + " must be 3 to 100 characters."));
        }
        if (p.addr1().isBlank() || p.addr1().trim().length() > 100) {
            issues.add(err("Address line 1 of " + who + " must be 1 to 100 characters."));
        }
        if (p.loc().trim().length() < 3 || p.loc().trim().length() > 50) {
            issues.add(err("The town or city of " + who + " must be 3 to 50 characters."));
        }
        if (!Gstin.validPin(p.pin())) {
            issues.add(err("The PIN code of " + who + " must be six digits not starting with 0."));
        }
        if (issues.size() == before) {
            for (String s : List.of(p.legalName(), p.tradeName(), p.addr1(), p.addr2(), p.loc())) {
                latin(s, who, issues);
            }
        }
    }

    /**
     * The PDF uses the standard Helvetica font, which holds only Latin characters; anything else would print as a
     * wrong character on a tax document, so it is refused at entry.
     */
    static void latin(String s, String where, List<Issue> issues) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || (c > 0x7E && c < 0xA0) || c > 0xFF) {
                issues.add(err("'" + s + "' in " + where + " has the character '" + c + "', which this tool's PDF cannot print."
                        + " Write it in Latin letters (for Rs use Rs)."));
                return;
            }
        }
    }

    // ---------------------------------------------------------------- documents

    /** A line as typed. */
    public record LineIn(String description, boolean service, String hsn, long qtyMilli, String unit, long pricePaise,
            long discount, int rateBp) {
    }

    /**
     * The form as typed. party is the buyer on a B2B document and the supplier on a self-invoice. pos null means
     * the default. pageToday is the date the page showed when it was opened, to catch a page left open overnight.
     */
    public record Form(String supplyType, String docType, String number, LocalDate date, Party party, Integer pos,
            Party shipTo, String country, String refNumber, LocalDate refDate, String note, List<LineIn> lines,
            LocalDate pageToday) {
    }

    /** A document worked out but not issued: what Issue would make, with every finding. */
    public record Computed(Form form, Party seller, Party buyer, int pos, Party shipTo, List<Line> lines,
            Applicability applicability, List<Issue> issues) {

        public boolean ok() {
            return issues.stream().noneMatch(i -> i.level().equals("error"));
        }

        public long total() {
            return lines.stream().mapToLong(Line::total).sum();
        }
    }

    public static String fy(LocalDate d) {
        int y = d.getMonthValue() >= 4 ? d.getYear() : d.getYear() - 1;
        return y + "-" + String.format("%02d", (y + 1) % 100);
    }

    /** Works out a document from the form. Nothing is saved. */
    public Computed compute(Form f, LocalDate today) {
        List<Issue> issues = new ArrayList<>();
        if (!Model.SUPPLY_TYPES.contains(f.supplyType())) {
            throw new IllegalArgumentException("choose what kind of document this is (B2B, RCMDOM or RCMIMP), not '" + f.supplyType() + "'");
        }
        boolean self = !f.supplyType().equals("B2B");
        boolean imp = f.supplyType().equals("RCMIMP");
        if (!List.of("INV", "CRN", "DBN").contains(f.docType()) || (self && !f.docType().equals("INV"))) {
            throw new IllegalArgumentException(self ? "a self-invoice is a document of type INV; this tool makes no credit or debit notes on self-invoices"
                    : "document type must be INV, CRN or DBN, not '" + f.docType() + "'");
        }
        if (!settingsComplete()) {
            issues.add(err("Fill in your business under Settings first: your GSTIN, name and address go on every document."));
        }
        Party business = settings.business();
        checkDate(f.date(), today, f.pageToday(), issues);
        checkNumber(f.number(), f.date(), issues);

        // ---- the other party
        Party in = f.party();
        String who = self ? "the supplier" : "the buyer";
        Party other;
        if (in == null || in.blank()) {
            issues.add(err("Fill in " + who + "."));
            other = new Party("", "", "", "", "", "", "", 0);
        } else if (!self) {
            int st = gstinState(in.gstin(), "the buyer's GSTIN", issues);
            String g = Gstin.normalise(in.gstin());
            if (!g.isEmpty() && g.equals(business.gstin())) {
                issues.add(err("The buyer's GSTIN is your own. A supply to another registration of yours has its own GSTIN."));
            }
            checkParty(in, who, issues);
            other = clean(in, g, st);
        } else {
            if (!Gstin.normalise(in.gstin()).isEmpty()) {
                issues.add(err("A supplier with a GSTIN issues its own invoice. A self-invoice is for a supplier who is not registered"
                        + (imp ? " in India" : "") + ": leave the GSTIN empty."));
            }
            Party p = in;
            if (imp) {
                p = new Party("", in.legalName(), in.tradeName(), in.addr1(), in.addr2(), in.loc(),
                        in.pin().isBlank() ? Irp.FOREIGN_PIN : in.pin(), Model.FOREIGN);
            } else if (!Gstin.STATES.containsKey(in.state())) {
                issues.add(err("Choose the state the supplier is in."));
            }
            checkParty(p, who, issues);
            other = clean(p, "", p.state());
        }
        String country = f.country() == null ? "" : f.country().trim().toUpperCase();
        if (imp && (!country.matches("[A-Z]{2}") || country.equals("IN"))) {
            issues.add(err("Enter the supplier's country as its two-letter ISO code (for example US, GB, SG), not India."));
        }
        if (!imp) {
            country = "";
        }
        Party seller = self ? other : business;
        Party buyer = self ? business : other;

        int pos = f.pos() != null && f.pos() > 0 ? f.pos() : buyer.state();
        if (!Gstin.STATES.containsKey(pos)) {
            issues.add(err("Choose the place of supply."));
        }

        // ---- ship-to: optional (GSTN's compulsory ship-to GSTIN is on hold)
        Party ship = null;
        if (f.shipTo() != null && !f.shipTo().blank()) {
            Party s = f.shipTo();
            String g = Gstin.normalise(s.gstin());
            int st = s.state();
            if (!g.isEmpty()) {
                st = gstinState(g, "the ship-to GSTIN", issues);
            } else if (!Gstin.STATES.containsKey(st)) {
                issues.add(err("Choose the state of the ship-to address."));
            }
            checkParty(s, "the ship-to address", issues);
            ship = clean(s, g, st);
        }

        // ---- lines
        boolean intra = !imp && pos == seller.state();
        List<Line> lines = new ArrayList<>();
        if (f.lines() == null || f.lines().isEmpty()) {
            issues.add(err("Add at least one line."));
        } else if (f.lines().size() > 999) {
            issues.add(err("This tool takes at most 999 lines on one document."));
        }
        for (int i = 0; f.lines() != null && i < f.lines().size(); i++) {
            LineIn l = f.lines().get(i);
            String n = "Line " + (i + 1) + ": ";
            String hsn = l.hsn() == null ? "" : l.hsn().replaceAll("\\s", "");
            if (l.description() == null || l.description().isBlank() || l.description().trim().length() > 300) {
                issues.add(err(n + "describe the goods or service in 1 to 300 characters."));
            } else {
                latin(l.description(), "line " + (i + 1), issues);
            }
            if (!hsn.matches("[0-9]{4}|[0-9]{6}|[0-9]{8}")) {
                issues.add(err(n + "the " + (l.service() ? "SAC" : "HSN") + " must be 4, 6 or 8 digits, not '" + l.hsn() + "'."));
            } else {
                if (l.service() != hsn.startsWith("99")) {
                    issues.add(err(n + (l.service() ? "a service code (SAC) starts with 99; " + hsn + " is a goods HSN."
                            : "HSN " + hsn + " starts with 99, which is a service code: mark the line as a service, or correct the HSN.")));
                }
                if (hsn.length() == 4) {
                    if (settings.aato() != null && settings.aato() > HSN6_TURNOVER) {
                        issues.add(err(n + "code " + hsn + " has 4 digits. With last year's turnover above Rs 5 crore it needs at least 6 (Notification 78/2020-Central Tax)."));
                    } else if (settings.aato() == null) {
                        issues.add(warn(n + "code " + hsn + " has 4 digits. If last year's turnover was above Rs 5 crore it needs at least 6 (Notification 78/2020-Central Tax). Enter your AATO under Settings so the tool can tell."));
                    }
                }
            }
            if (imp && !l.service()) {
                issues.add(err(n + "an import of services self-invoice holds services only. Imported goods are taxed through the bill of entry."));
            }
            String unit = l.unit() == null ? "" : l.unit().trim();
            if (unit.isEmpty() ? !l.service() : !Model.UNITS.contains(unit)) {
                issues.add(err(n + (unit.isEmpty() ? "goods need a unit." : "unit '" + unit + "' is not one of " + Model.UNITS + ".")));
            }
            if (l.qtyMilli() <= 0) {
                issues.add(err(n + "quantity must be above zero."));
            }
            if (l.pricePaise() <= 0) {
                issues.add(err(n + "price per unit must be above zero."));
            }
            long gross = Money.lineValue(l.qtyMilli(), l.pricePaise());
            if (l.discount() > gross) {
                issues.add(err(n + "the discount (Rs " + Money.inr(l.discount()) + ") is more than the value (Rs " + Money.inr(gross) + ")."));
            }
            long taxable = Math.max(0, gross - l.discount());
            if (gross > 0 && taxable == 0) {
                issues.add(err(n + "nothing is left to bill after the discount."));
            }
            if (!Model.RATES.contains(l.rateBp())) {
                issues.add(err(n + Money.rate(l.rateBp()) + "% is not a GST rate this tool accepts (" + rateList() + ")."));
            } else if ((l.rateBp() == 1200 || l.rateBp() == 2800) && f.date() != null && !f.date().isBefore(RATIONALISATION)) {
                issues.add(warn(n + Money.rate(l.rateBp()) + "% after 22 September 2025: most goods and services left the 12% and 28% rates then (Notification 9/2025-Central Tax (Rate)). Check the rate for " + hsn + "."));
            }
            long c = intra ? Money.tax(taxable, l.rateBp(), 2) : 0;
            long g = intra ? 0 : Money.tax(taxable, l.rateBp(), 1);
            if (l.rateBp() > 0 && taxable > 0 && c == 0 && g == 0) {
                issues.add(warn(n + "the tax on Rs " + Money.inr(taxable) + " at " + Money.rate(l.rateBp()) + "% rounds to nothing. The line is still taxable."));
            }
            lines.add(new Line(l.description() == null ? "" : String.join(" ", l.description().trim().split("\\s+")),
                    l.service(), hsn, l.qtyMilli(), unit, l.pricePaise(), gross, l.discount(), taxable, l.rateBp(), c, c, g));
        }
        if (!lines.isEmpty() && lines.stream().allMatch(l -> l.rateBp() == 0)) {
            issues.add(err("Every line is at 0%. A wholly nil-rated or exempt supply gets a bill of supply, not an e-invoice"
                    + " (GST e-invoice FAQ version 1.3, Q11). This tool does not make bills of supply."));
        }
        if (f.note() != null) {
            if (f.note().length() > 200) {
                issues.add(err("The note can be at most 200 characters."));
            }
            latin(f.note(), "the note", issues);
        }

        // ---- credit and debit notes
        if (!f.docType().equals("INV")) {
            checkReference(f, other, issues);
        }

        Applicability app = f.date() == null ? new Applicability("UNKNOWN", "Enter the document date.")
                : applicability(f.supplyType(), f.date());
        if (f.date() != null && !f.date().isAfter(today) && app.goesToIrp()) {
            Issue w = reportingWindow(f.date(), today);
            if (w != null) {
                issues.add(w);
            }
        }
        return new Computed(f, seller, buyer, pos, ship, lines, app, issues);
    }

    private static String rateList() {
        return String.join(", ", Model.RATES.stream().map(r -> Money.rate(r) + "%").toList());
    }

    private void checkReference(Form f, Party buyer, List<Issue> issues) {
        String kind = f.docType().equals("CRN") ? "credit note" : "debit note";
        String ref = f.refNumber() == null ? "" : f.refNumber().trim();
        if (!ref.matches(NUMBER)) {
            issues.add(err("Enter the number of the invoice this " + kind + " corrects."));
            return;
        }
        if (f.refDate() == null) {
            issues.add(err("Enter the date of invoice " + ref + "."));
            return;
        }
        if (f.date() != null && f.refDate().isAfter(f.date())) {
            issues.add(err("A " + kind + " cannot be dated before the invoice it corrects (" + f.refDate() + ")."));
        }
        Document orig = null;
        for (Document d : docs) {
            if (d.docType().equals("INV") && !d.selfInvoice() && d.number().equalsIgnoreCase(ref) && d.fy().equals(fy(f.refDate()))) {
                orig = d;
            }
        }
        if (orig == null) {
            issues.add(warn("Invoice " + ref + " of " + f.refDate() + " is not in this register, so the tool cannot check it: make sure the number, date and buyer are right."));
        } else {
            if (!orig.date().equals(f.refDate())) {
                issues.add(err("Invoice " + orig.number() + " in this register is dated " + orig.date() + ", not " + f.refDate() + "."));
            }
            if (!orig.buyer().gstin().equals(buyer.gstin())) {
                issues.add(err("Invoice " + orig.number() + " was issued to " + orig.buyer().gstin() + ", not " + buyer.gstin() + "."));
            }
            if (orig.dead()) {
                issues.add(err("Invoice " + orig.number() + " is cancelled or void: there is nothing to correct."));
            }
        }
        LocalDate s34 = LocalDate.of(Integer.parseInt(fy(f.refDate()).substring(0, 4)) + 1, 11, 30);
        if (f.docType().equals("CRN") && f.date() != null && f.date().isAfter(s34)) {
            issues.add(warn("The supply on " + ref + " was made in " + fy(f.refDate()) + ". Section 34(2) of the CGST Act lets a credit note reduce your tax only if it is declared by 30 November after that year ("
                    + s34 + "), or by the annual return if filed earlier. The GST on this credit note will not come off your tax: ask your adviser before you refund it."));
        }
    }

    private static Issue err(String text) {
        return new Issue("error", text);
    }

    private static Issue warn(String text) {
        return new Issue("warn", text);
    }

    private static String cap(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static void checkDate(LocalDate date, LocalDate today, LocalDate pageToday, List<Issue> issues) {
        if (date == null) {
            issues.add(err("Enter the document date."));
        } else if (date.isAfter(today)) {
            issues.add(err("The document date " + date + " is after today (" + today + ")."));
        } else if (pageToday != null && date.equals(pageToday) && !pageToday.equals(today)) {
            issues.add(err("This page was opened on " + pageToday + " and the date still says " + pageToday + ". Today is " + today + ": check the date."));
        }
    }

    /** Upper-case with every character that is not a letter or digit removed, so INV/12, inv-12 and INV 12 meet. */
    public static String lookAlike(String number) {
        return number.toUpperCase().replaceAll("[^A-Z0-9]", "");
    }

    private void checkNumber(String raw, LocalDate date, List<Issue> issues) {
        String number = raw == null ? "" : raw.trim();
        if (!number.matches(NUMBER)) {
            issues.add(err("The document number '" + number + "' must be 1 to 16 letters, digits, / or -, and must not start with 0, / or - (Rule 46 CGST Rules)."));
            return;
        }
        if (date == null) {
            return;
        }
        String fy = fy(date);
        for (Document d : docs) {
            if (!d.fy().equals(fy)) {
                continue;
            }
            if (d.number().equalsIgnoreCase(number)) {
                issues.add(err("Number " + number + " is already used in " + fy + " by " + d.kindLabel().toLowerCase() + " of " + d.date()
                        + (d.dead() ? " (cancelled or void numbers are never reused)" : "") + ". A number is used once a year; the IRP refuses a duplicate."));
                return;
            }
        }
        for (Document d : docs) {
            if (d.fy().equals(fy) && lookAlike(d.number()).equals(lookAlike(number))) {
                issues.add(warn("Number " + number + " looks like " + d.number() + " (" + d.kindLabel().toLowerCase() + " of " + d.date() + "). Check it is not the same document typed another way."));
                return;
            }
        }
    }

    private static final Pattern TRAILING = Pattern.compile("^(.*?)([0-9]+)$");

    /** The next number in a series this year: the last one used, with its trailing number one up. Nothing is reserved. */
    public String suggestNumber(String series, LocalDate date) {
        String fy = fy(date);
        String last = null;
        for (Document d : docs) {
            if (d.fy().equals(fy) && series(d).equals(series)) {
                last = d.number();
            }
        }
        if (last == null) {
            return switch (series) {
                case "CRN" -> "CN/1";
                case "DBN" -> "DN/1";
                case "SELF" -> "SI/1";
                default -> "INV/1";
            };
        }
        Matcher m = TRAILING.matcher(last);
        if (!m.matches()) {
            return last + "-2";
        }
        String digits = m.group(2);
        String next = String.valueOf(Long.parseLong(digits) + 1);
        while (next.length() < digits.length()) {
            next = "0" + next;
        }
        return m.group(1) + next;
    }

    /** INV, CRN, DBN for sales documents, SELF for self-invoices. */
    public static String series(Document d) {
        return d.selfInvoice() ? "SELF" : d.docType();
    }

    /** Whether a document needs an IRN, with the rule the answer comes from. Worked out from current settings. */
    public Applicability applicability(String supplyType, LocalDate date) {
        boolean self = !supplyType.equals("B2B");
        if (self && date.isBefore(params.rcmVoluntaryFrom())) {
            return new Applicability("NOT_REQUIRED", "Self-invoices go to the IRP only from " + params.rcmVoluntaryFrom()
                    + " (supply types RCMDOM and RCMIMP, Notification 04/2026-Central Tax). This one is dated " + date + ".");
        }
        if (settings.highestTurnover() == null) {
            return new Applicability("UNKNOWN", "Enter under Settings the highest aggregate turnover of any completed financial year from 2017-18. Until then the tool cannot say whether this needs an IRN.");
        }
        if (date.isBefore(params.thresholdFrom())) {
            return new Applicability("UNKNOWN", "This tool holds the e-invoice threshold only from " + params.thresholdFrom() + "; check the threshold that applied on " + date + ".");
        }
        String t = "Rs " + Money.inr(params.eInvoiceThreshold());
        String yours = "Your highest turnover (Rs " + Money.inr(settings.highestTurnover()) + ")";
        boolean over = settings.highestTurnover() > params.eInvoiceThreshold();
        if (!over) {
            return new Applicability("NOT_REQUIRED", yours + " does not exceed " + t + " (Rule 48(4) CGST Rules, Notification 10/2023-Central Tax). "
                    + "E-invoicing applies from the financial year after the first one in which it does (Notification 13/2020-Central Tax: turnover \"in any preceding financial year\"). The IRP does not take e-invoices from a business below the threshold.");
        }
        String base = yours + " exceeds " + t + " (Rule 48(4) CGST Rules, Notification 10/2023-Central Tax, from 1 August 2023). ";
        if (!self) {
            return new Applicability("REQUIRED", base + "A B2B invoice, credit note or debit note is valid only with an IRN and the signed QR code (Rule 48(5)).");
        }
        if (date.isBefore(params.rcmIrnFrom())) {
            return new Applicability("OPTIONAL", base + "Self-invoices need an IRN from " + params.rcmIrnFrom()
                    + " (Notification 04/2026-Central Tax). Before that the IRP takes them, but you may also issue this one without an IRN.");
        }
        return new Applicability("REQUIRED", base + "From " + params.rcmIrnFrom() + " a self-invoice on a reverse-charge purchase"
                + " needs an IRN too (Notification 04/2026-Central Tax); without one it is not treated as an invoice (Rule 48(5)).");
    }

    public Applicability applicability(Document d) {
        return applicability(d.supplyType(), d.date());
    }

    /** Issues the computed document: appends it to the register with the time it was recorded. */
    public Document issue(Computed c, LocalDateTime now) {
        if (!c.ok()) {
            List<String> errs = c.issues().stream().filter(i -> i.level().equals("error")).map(Issue::text).toList();
            throw new IllegalStateException("not issued: " + String.join(" ", errs));
        }
        Form f = c.form();
        Document d = new Document(docs.size() + 1, f.supplyType(), f.docType(), f.number().trim(), fy(f.date()), f.date(),
                now.format(STAMP), c.seller(), c.buyer(), c.pos(), c.shipTo(),
                f.supplyType().equals("RCMIMP") ? f.country().trim().toUpperCase() : "", List.copyOf(c.lines()),
                f.docType().equals("INV") ? "" : f.refNumber().trim(), f.docType().equals("INV") ? null : f.refDate(),
                f.note() == null ? "" : f.note().trim(), new ArrayList<>());
        docs.add(d);
        return d;
    }

    public Document doc(int id) {
        if (id < 1 || id > docs.size()) {
            throw new IllegalArgumentException("no document " + id);
        }
        return docs.get(id - 1);
    }

    /** A live credit or debit note against this invoice blocks cancelling or voiding it. */
    private void noLiveNotes(Document d) {
        for (Document x : docs) {
            if (!x.docType().equals("INV") && x.refNumber().equalsIgnoreCase(d.number()) && d.date().equals(x.refDate()) && !x.dead()) {
                throw new IllegalStateException(x.kindLabel().toLowerCase() + " " + x.number() + " stands against " + d.number() + ": deal with it first");
            }
        }
    }

    /** Records the IRP's reply after checking it belongs to this document. */
    public Event recordIrn(int id, String raw, LocalDateTime now) {
        Document d = doc(id);
        if (d.dead()) {
            throw new IllegalStateException(d.number() + " is cancelled or void");
        }
        if (d.irn() != null) {
            throw new IllegalStateException(d.number() + " already has IRN " + d.irn().irn());
        }
        Applicability app = applicability(d);
        if (!app.goesToIrp()) {
            throw new IllegalStateException(d.number() + " does not go to the IRP on what the tool knows: " + app.reason());
        }
        Signed.Response r = Signed.parseResponse(raw);
        LocalDateTime ack = LocalDateTime.parse(r.ackDt(), STAMP);
        if (ack.isAfter(now.plusMinutes(10))) {
            throw new IllegalStateException("the reply's AckDt " + r.ackDt() + " is in the future (now " + now.format(STAMP) + "): it is not a real acknowledgement, or this computer's clock is wrong");
        }
        if (ack.toLocalDate().isBefore(d.date())) {
            throw new IllegalStateException("the reply's AckDt " + r.ackDt() + " is before the document date " + d.date() + ": it belongs to another document");
        }
        Signed.QrData q = Signed.decodeQr(r.signedQr());
        List<String> bad = Signed.crossCheck(d, r, q);
        if (!bad.isEmpty()) {
            throw new IllegalStateException("this reply does not belong to " + d.number() + ": " + String.join(" ", bad));
        }
        boolean verified = false;
        if (!settings.irpKeyPem().isBlank()) {
            Signed.verify(r.signedQr(), Signed.publicKey(settings.irpKeyPem()));
            verified = true;
        }
        Event e = new Event("IRN", now.format(STAMP), r.irn(), r.ackNo(), r.ackDt(), r.signedQr(), verified, "", "");
        d.events().add(e);
        return e;
    }

    /** Cancellation reasons as the IRP numbers them. Carried over from the sibling tool; check against the IRP. */
    public static final Map<String, String> CANCEL_REASONS = Map.of("1", "Duplicate", "2", "Data entry mistake",
            "3", "Order cancelled", "4", "Other");

    /** Records a cancellation the owner made on the IRP. Allowed only inside the IRP's window from the acknowledgement. */
    public void recordCancel(int id, String reason, String remark, LocalDateTime now) {
        Document d = doc(id);
        Event irn = d.irn();
        if (irn == null || d.dead()) {
            throw new IllegalStateException(d.number() + " has no live IRN to cancel");
        }
        if (!CANCEL_REASONS.containsKey(reason)) {
            throw new IllegalArgumentException("choose a cancellation reason");
        }
        if (remark == null || remark.isBlank()) {
            throw new IllegalArgumentException("write why it was cancelled");
        }
        LocalDateTime ack;
        try {
            ack = LocalDateTime.parse(irn.ackDt(), STAMP);
        } catch (DateTimeParseException e) {
            throw new IllegalStateException("the recorded AckDt cannot be read");
        }
        if (Duration.between(ack, now).toMinutes() > params.cancelHours() * 60L) {
            throw new IllegalStateException("the IRN was acknowledged at " + irn.ackDt() + ", more than " + params.cancelHours()
                    + " hours ago. The IRP no longer cancels it: raise a credit note instead");
        }
        noLiveNotes(d);
        d.events().add(new Event("CANCEL", now.format(STAMP), "", "", "", "", false, reason + " " + CANCEL_REASONS.get(reason), remark.trim()));
    }

    /**
     * Voids a document that never got an IRN when it needed one (or a self-invoice without one): it was never
     * valid, or never used. Its number stays used and is never given out again.
     */
    public void recordVoid(int id, String remark, LocalDateTime now) {
        Document d = doc(id);
        if (d.dead()) {
            throw new IllegalStateException(d.number() + " is already cancelled or void");
        }
        if (d.irn() != null) {
            throw new IllegalStateException(d.number() + " has an IRN: cancel it on the IRP within the window, or raise a credit note");
        }
        if (!d.selfInvoice() && applicability(d).status().equals("NOT_REQUIRED")) {
            throw new IllegalStateException(d.number() + " needs no IRN, so it was valid when issued. Correct it with a credit note");
        }
        if (remark == null || remark.isBlank()) {
            throw new IllegalArgumentException("write why it is void");
        }
        noLiveNotes(d);
        d.events().add(new Event("VOID", now.format(STAMP), "", "", "", "", false, "", remark.trim()));
    }

    /** IRN, IRN_NEEDED, IRN_OPTIONAL, NO_IRN_NEEDED, IRN_UNKNOWN, CANCELLED or VOID. */
    public String status(Document d) {
        if (d.last("CANCEL") != null) {
            return "CANCELLED";
        }
        if (d.last("VOID") != null) {
            return "VOID";
        }
        if (d.irn() != null) {
            return "IRN";
        }
        return switch (applicability(d).status()) {
            case "REQUIRED" -> "IRN_NEEDED";
            case "OPTIONAL" -> "IRN_OPTIONAL";
            case "NOT_REQUIRED" -> "NO_IRN_NEEDED";
            default -> "IRN_UNKNOWN";
        };
    }

    /**
     * The IRP's reporting window: an error when the IRP would refuse a document of this date as too old, a
     * warning when the AATO needed to tell is missing, else null.
     */
    public Issue reportingWindow(LocalDate date, LocalDate today) {
        long age = Duration.between(date.atStartOfDay(), today.atStartOfDay()).toDays();
        // The document date is day 1: the GSTN advisory says one dated 1 April cannot be reported after 30 April.
        LocalDate last = date.plusDays(params.reportingDays() - 1L);
        if (!today.isAfter(last)) {
            return null;
        }
        String rule = "With AATO of Rs " + Money.inr(params.reportingAato()) + " or more the IRP accepts a document only within "
                + params.reportingDays() + " days, counting its date as day 1. This one dated " + date
                + " could be reported until " + last + "; it is " + age + " days old.";
        if (settings.aato() == null) {
            return warn(rule + " Enter your AATO under Settings so the tool can tell.");
        }
        if (settings.aato() >= params.reportingAato()) {
            return err(rule + " It cannot be reported now: talk to your adviser.");
        }
        return null;
    }
}
