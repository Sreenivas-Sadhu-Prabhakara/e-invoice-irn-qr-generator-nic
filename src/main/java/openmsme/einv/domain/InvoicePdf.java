package openmsme.einv.domain;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import openmsme.einv.domain.Model.Applicability;
import openmsme.einv.domain.Model.Document;
import openmsme.einv.domain.Model.Event;
import openmsme.einv.domain.Model.Line;
import openmsme.einv.domain.Model.Party;

/**
 * The printed e-invoice as a PDF, in this tool's own layout (not a prescribed form). A document that needs an
 * IRN and has none, one the tool cannot judge, and a cancelled or void one print with a banner saying it is not
 * valid. The QR carries the IRP's signed text exactly as the IRP returned it.
 */
public final class InvoicePdf {

    private InvoicePdf() {
    }

    private static final double L = 36;
    private static final double R = Pdf.W - 36;
    private static final double BOTTOM = Pdf.H - 60;
    /** Point size of the figures in the line table. */
    private static final double FIG = 7.5;

    /** The banner for a document that must not be used as it stands, or null. */
    public static String banner(String status) {
        return switch (status) {
            case "IRN_NEEDED" -> "NOT VALID AS AN INVOICE: NO IRN YET. It needs an IRN and the signed QR from the IRP (Rule 48(5) CGST Rules).";
            case "IRN_UNKNOWN" -> "DRAFT: NOT TO BE ISSUED. The tool cannot tell whether this needs an IRN: enter your highest turnover under Settings.";
            case "CANCELLED" -> "IRN CANCELLED ON THE IRP. NOT VALID.";
            case "VOID" -> "VOID. NOT VALID.";
            default -> null;
        };
    }

    public static String title(Document d) {
        if (d.selfInvoice()) {
            return d.supplyType().equals("RCMIMP") ? "SELF-INVOICE: IMPORT OF SERVICES" : "SELF-INVOICE: REVERSE CHARGE";
        }
        return switch (d.docType()) {
            case "CRN" -> "CREDIT NOTE";
            case "DBN" -> "DEBIT NOTE";
            default -> "TAX INVOICE";
        };
    }

    public static byte[] render(Document d, String status, Applicability app) {
        Pdf p = new Pdf();
        double y = 50;
        p.text(L, y, 15, true, title(d));
        p.textRight(R, y - 4, 9, false, "No. " + d.number() + "   Date " + Irp.date(d.date()));
        p.textRight(R, y + 8, 7, false, "Financial year " + d.fy() + "   Recorded " + d.recordedAt() + " IST");
        y += 14;

        String banner = banner(status);
        if (banner != null) {
            List<String> b = Pdf.wrap(banner, R - L - 16, 10, true);
            double h = 10 + 13 * b.size();
            p.color(0.70, 0.07, 0.07);
            p.box(L, y, R - L, h, 1.5);
            for (int i = 0; i < b.size(); i++) {
                p.text(L + 8, y + 15 + 13 * i, 10, true, b.get(i));
            }
            p.color(0, 0, 0);
            y += h + 10;
        } else {
            y += 4;
        }

        // ---- parties
        double mid = (L + R) / 2;
        double y1 = party(p, L, y, d.selfInvoice() ? "Supplier (not registered)" : "Supplier", d.seller(), d.country());
        double y2 = party(p, mid + 6, y, d.selfInvoice() ? "Recipient (issues this self-invoice)" : "Recipient", d.buyer(), "");
        y = Math.max(y1, y2) + 6;
        if (d.shipTo() != null) {
            y = party(p, L, y, "Ship to", d.shipTo(), "") + 6;
        }
        p.line(L, y, R, y, 0.5);
        y += 12;
        String pos = Gstin.STATES.getOrDefault(d.pos(), "?") + " (" + String.format("%02d", d.pos()) + ")";
        p.text(L, y, 8, false, "Place of supply: " + pos + "     Supply: " + (d.intra() ? "intra-state (CGST + SGST)" : "inter-state (IGST)")
                + "     Tax payable on reverse charge: " + (d.selfInvoice() ? "Yes" : "No"));
        y += 11;
        p.text(L, y, 8, false, "E-invoice supply type: " + d.supplyType() + "     Document type: " + d.docType()
                + (d.refNumber().isEmpty() ? "" : "     Against invoice " + d.refNumber() + " dated " + Irp.date(d.refDate())));
        y += 10;

        // ---- e-invoice block
        Event irn = d.irn();
        if (irn != null) {
            y += 6;
            double qrSize = 180; // about 64 mm: a 1,450-character signed QR (version 31) then has modules of 0.43 mm
            Qr q = Qr.encode(irn.signedQr().getBytes(StandardCharsets.UTF_8));
            p.qr(q, R - qrSize, y, qrSize);
            double ty = y + 14;
            p.text(L, ty, 9, true, "e-Invoice details from the IRP");
            ty += 13;
            p.text(L, ty, 8, false, "IRN:");
            p.text(L + 50, ty, 8, false, irn.irn().substring(0, 32));
            p.text(L + 50, ty + 10, 8, false, irn.irn().substring(32));
            ty += 24;
            p.text(L, ty, 8, false, "Ack No:");
            p.text(L + 50, ty, 8, false, irn.ackNo());
            ty += 11;
            p.text(L, ty, 8, false, "Ack Date:");
            p.text(L + 50, ty, 8, false, irn.ackDt());
            ty += 14;
            for (String s : Pdf.wrap(irn.signatureVerified()
                    ? "The QR's signature was checked against the IRP public key on file in this tool."
                    : "The QR's signature was NOT checked by this tool (no IRP public key on file). Its fields were compared with this document.",
                    R - L - qrSize - 20, 7, false)) {
                p.text(L, ty, 7, false, s);
                ty += 9;
            }
            p.text(L, ty + 2, 7, false, "The QR holds the signed text exactly as the IRP returned it.");
            y = Math.max(ty + 8, y + qrSize) + 4;
        } else if (banner == null) {
            y += 4;
            for (String s : Pdf.wrap("No IRN on this document. " + app.reason(), R - L, 7.5, false)) {
                p.text(L, y + 8, 7.5, false, s);
                y += 10;
            }
            y += 4;
        }

        // ---- lines
        // left edges; each amount column is wide enough for 1,23,45,678.00 at 8 pt
        double[] col = {L, L + 14, L + 150, L + 205, L + 262, L + 310, L + 372, L + 398, L + 460};
        String[] head = {"#", "Description, HSN / SAC", "Qty, unit", "Price (Rs)", "Disc. (Rs)", "Taxable (Rs)", "GST %",
            d.intra() ? "CGST / SGST (Rs)" : "IGST (Rs)", "Total (Rs)"};
        y = header(p, col, head, y + 6);
        int n = 1;
        for (Line l : d.lines()) {
            List<String> desc = Pdf.wrap(l.description(), col[2] - col[1] - 6, 8, false);
            int rows = Math.max(desc.size() + 1, d.intra() ? 2 : 1);
            double h = rows * 10 + 4;
            if (y + h > BOTTOM) {
                p.newPage();
                y = header(p, col, head, 50);
            }
            double ry = y + 9;
            p.text(col[0], ry, 8, false, String.valueOf(n++));
            for (int i = 0; i < desc.size(); i++) {
                p.text(col[1], ry + 10 * i, 8, false, desc.get(i));
            }
            p.text(col[1], ry + 10 * desc.size(), 7, false, (l.service() ? "SAC " : "HSN ") + l.hsn());
            p.textRight(col[3] - 4, ry, FIG, false, Money.qty(l.qtyMilli()) + (l.unit().isEmpty() ? "" : " " + l.unit()));
            p.textRight(col[4] - 4, ry, FIG, false, Money.inr(l.pricePaise()));
            p.textRight(col[5] - 4, ry, FIG, false, Money.inr(l.discount()));
            p.textRight(col[6] - 4, ry, FIG, false, Money.inr(l.taxable()));
            p.textRight(col[7] - 4, ry, FIG, false, Money.rate(l.rateBp()));
            if (d.intra()) {
                p.textRight(col[8] - 4, ry, FIG, false, Money.inr(l.cgst()));
                p.textRight(col[8] - 4, ry + 10, FIG, false, Money.inr(l.sgst()));
            } else {
                p.textRight(col[8] - 4, ry, FIG, false, Money.inr(l.igst()));
            }
            p.textRight(R, ry, FIG, false, Money.inr(l.total()));
            y += h;
            p.line(L, y, R, y, 0.3);
        }

        // ---- totals
        List<String[]> totals = new ArrayList<>();
        totals.add(new String[] {"Taxable value", Money.inr(d.taxableTotal())});
        if (d.intra()) {
            totals.add(new String[] {"CGST", Money.inr(d.cgst())});
            totals.add(new String[] {"SGST", Money.inr(d.sgst())});
        } else {
            totals.add(new String[] {"IGST", Money.inr(d.igst())});
        }
        totals.add(new String[] {d.selfInvoice() ? "Total, tax paid by the recipient (Rs)" : "Total invoice value (Rs)", Money.inr(d.total())});
        if (y + 14 * totals.size() + 110 > BOTTOM) {
            p.newPage();
            y = 50;
        }
        y += 14;
        for (int i = 0; i < totals.size(); i++) {
            boolean last = i == totals.size() - 1;
            p.text(R - 230, y, last ? 9 : 8, last, totals.get(i)[0]);
            p.textRight(R, y, last ? 9 : 8, last, totals.get(i)[1]);
            y += last ? 14 : 11;
        }
        p.text(L, y, 7, false, "Amounts in Indian rupees. Tax is rounded half up to the paisa on each line and each tax head; totals are the sums of the lines.");
        y += 14;
        if (!d.note().isEmpty()) {
            for (String s : Pdf.wrap("Note: " + d.note(), R - L, 8, false)) {
                p.text(L, y, 8, false, s);
                y += 10;
            }
        }
        y += 26;
        p.textRight(R, y, 8, false, "For " + (d.selfInvoice() ? d.buyer().legalName() + " (recipient)" : d.seller().legalName()));
        y += 30;
        p.line(R - 160, y - 10, R, y - 10, 0.5);
        p.textRight(R, y, 8, false, "Authorised signatory");
        y += 18;
        for (String s : Pdf.wrap("Made with the e-Invoice IRN + QR Generator, part of Open MSME. The layout is this tool's own, not a prescribed form."
                + " The tool does not create IRNs: the IRN and QR above, if any, are as the IRP returned them.", R - L, 6.5, false)) {
            p.text(L, y, 6.5, false, s);
            y += 8;
        }

        int pages = p.pageCount();
        for (int i = 0; i < pages; i++) {
            p.onPage(i);
            p.color(0, 0, 0);
            p.textRight(R, Pdf.H - 30, 7, false, d.number() + "   page " + (i + 1) + " of " + pages);
            if (i > 0 && banner != null) {
                p.color(0.70, 0.07, 0.07);
                p.text(L, 30, 8, true, banner.substring(0, banner.indexOf('.') + 1));
                p.color(0, 0, 0);
            }
        }
        return p.bytes();
    }

    private static double header(Pdf p, double[] col, String[] head, double y) {
        p.line(L, y, R, y, 0.6);
        for (int i = 0; i < head.length; i++) {
            if (i < 2) {
                p.text(col[i], y + 10, 7, true, head[i]);
            } else {
                p.textRight(i + 1 < col.length ? col[i + 1] - 4 : R, y + 10, 7, true, head[i]);
            }
        }
        y += 14;
        p.line(L, y, R, y, 0.6);
        return y;
    }

    /** Prints a party block and returns the y below it. */
    private static double party(Pdf p, double x, double y, String label, Party s, String country) {
        double w = (R - L) / 2 - 8;
        p.text(x, y + 8, 7, true, label.toUpperCase());
        y += 20;
        List<String> rows = new ArrayList<>();
        rows.add(s.legalName());
        if (!s.tradeName().isEmpty()) {
            rows.add("Trade name: " + s.tradeName());
        }
        rows.add(s.addr1());
        if (!s.addr2().isEmpty()) {
            rows.add(s.addr2());
        }
        if (s.state() == Model.FOREIGN) {
            rows.add(s.loc() + ", country " + country);
            rows.add("GSTIN: none (supplier outside India)");
        } else {
            rows.add(s.loc() + " " + s.pin() + ", " + Gstin.STATES.getOrDefault(s.state(), "?") + " (" + String.format("%02d", s.state()) + ")");
            rows.add("GSTIN: " + (s.registered() ? s.gstin() : "none (unregistered)"));
        }
        boolean first = true;
        for (String r : rows) {
            for (String part : Pdf.wrap(r, w, first ? 9 : 8, first)) {
                p.text(x, y, first ? 9 : 8, first, part);
                y += first ? 11 : 10;
            }
            first = false;
        }
        return y;
    }
}
