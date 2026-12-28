package openmsme.einv.domain;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import openmsme.einv.domain.Model.Applicability;
import openmsme.einv.domain.Model.Document;
import openmsme.einv.domain.Model.Line;
import openmsme.einv.domain.Model.Params;
import openmsme.einv.domain.Model.Party;

/**
 * The e-invoice JSON the owner uploads to the IRP (through a GSP, an ERP or the IRP's own offline tool). This is
 * the ONLY file that knows the field layout, and it is this tool's own working rendition of FORM GST INV-01:
 * field names as used by the Open MSME e-invoice siblings, and for self-invoices (RCMDOM, RCMIMP) the rules one
 * GSP published on 27 October 2026 (supplier GSTIN "URP", reverse charge "Y", import of services always
 * inter-state with OrgCntry on every item). It was not validated against the published schema 1.2 file or a
 * live IRP. The IRP validates on upload and refuses what it does not accept, so a layout error shows up there,
 * never as a silently wrong IRN.
 */
public final class Irp {

    private Irp() {
    }

    /** What the tool writes for a supplier with no GSTIN (GSTZen, 27 Oct 2026). */
    public static final String URP = "URP";

    /** PIN written for a supplier outside India. Unverified: the export convention, not confirmed for RCMIMP. */
    public static final String FOREIGN_PIN = "999999";

    public static final String NOTICE = "This file uses this tool's own working layout of the e-invoice schema (FORM GST INV-01),"
            + " not checked against the published schema file or a live IRP. Check it against the schema your IRP or GSP is on before you rely on it;"
            + " the IRP refuses a file it does not accept.";

    private static final DateTimeFormatter DMY = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    public static String date(LocalDate d) {
        return d == null ? "" : d.format(DMY);
    }

    public static String gstin(Party p) {
        return p.registered() ? p.gstin() : URP;
    }

    /** Schema version written: 1.2 for a self-invoice (its supply types exist only there), else by document date. */
    public static String version(Document d, Params p) {
        return d.selfInvoice() || !d.date().isBefore(p.schema12From()) ? "1.2" : "1.1";
    }

    public static Map<String, Object> payload(Document d, Applicability app, Params p) {
        if (d.dead()) {
            throw new IllegalStateException(d.number() + " is cancelled or void");
        }
        if (d.irn() != null) {
            throw new IllegalStateException(d.number() + " already has an IRN; uploading it again would be refused as a duplicate");
        }
        if (!app.goesToIrp()) {
            throw new IllegalStateException(d.number() + " does not go to the IRP: " + app.reason());
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("Version", version(d, p));
        m.put("TranDtls", obj("TaxSch", "GST", "SupTyp", d.supplyType(), "RegRev", d.selfInvoice() ? "Y" : "N", "IgstOnIntra", "N"));
        m.put("DocDtls", obj("Typ", d.docType(), "No", d.number(), "Dt", date(d.date())));
        m.put("SellerDtls", party(d.seller(), null));
        m.put("BuyerDtls", party(d.buyer(), String.format("%02d", d.pos())));
        if (d.shipTo() != null) {
            m.put("ShipDtls", party(d.shipTo(), null));
        }
        List<Object> items = new ArrayList<>();
        BigDecimal zero = Money.decimal(0);
        int n = 1;
        for (Line l : d.lines()) {
            Map<String, Object> it = new LinkedHashMap<>();
            it.put("SlNo", String.valueOf(n++));
            it.put("PrdDesc", l.description());
            it.put("IsServc", l.service() ? "Y" : "N");
            it.put("HsnCd", l.hsn());
            it.put("Qty", BigDecimal.valueOf(l.qtyMilli(), 3));
            if (!l.unit().isEmpty()) {
                it.put("Unit", l.unit());
            }
            it.put("UnitPrice", Money.decimal(l.pricePaise()));
            it.put("TotAmt", Money.decimal(l.gross()));
            it.put("Discount", Money.decimal(l.discount()));
            it.put("AssAmt", Money.decimal(l.taxable()));
            it.put("GstRt", BigDecimal.valueOf(l.rateBp(), 2));
            it.put("IgstAmt", Money.decimal(l.igst()));
            it.put("CgstAmt", Money.decimal(l.cgst()));
            it.put("SgstAmt", Money.decimal(l.sgst()));
            it.put("CesRt", zero);
            it.put("CesAmt", zero);
            it.put("OthChrg", zero);
            it.put("TotItemVal", Money.decimal(l.total()));
            if (!d.country().isEmpty()) {
                it.put("OrgCntry", d.country());
            }
            items.add(it);
        }
        m.put("ItemList", items);
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("AssVal", Money.decimal(d.taxableTotal()));
        v.put("CgstVal", Money.decimal(d.cgst()));
        v.put("SgstVal", Money.decimal(d.sgst()));
        v.put("IgstVal", Money.decimal(d.igst()));
        v.put("CesVal", zero);
        v.put("StCesVal", zero);
        v.put("Discount", zero); // line discounts are already out of AssAmt; this is the invoice-level discount
        v.put("OthChrg", zero);
        v.put("RndOffAmt", zero);
        v.put("TotInvVal", Money.decimal(d.total()));
        m.put("ValDtls", v);
        if (!d.docType().equals("INV")) {
            m.put("RefDtls", obj("InvRm", clip((d.docType().equals("CRN") ? "Credit" : "Debit") + " note against " + d.refNumber(), 100),
                    "PrecDocDtls", List.of(obj("InvNo", d.refNumber(), "InvDt", date(d.refDate())))));
        }
        return m;
    }

    private static Map<String, Object> party(Party p, String pos) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("Gstin", gstin(p));
        m.put("LglNm", p.legalName());
        if (!p.tradeName().isEmpty()) {
            m.put("TrdNm", p.tradeName());
        }
        if (pos != null) {
            m.put("Pos", pos);
        }
        m.put("Addr1", p.addr1());
        if (!p.addr2().isEmpty()) {
            m.put("Addr2", p.addr2());
        }
        m.put("Loc", p.loc());
        m.put("Pin", Integer.parseInt(p.pin()));
        m.put("Stcd", String.format("%02d", p.state()));
        return m;
    }

    private static Map<String, Object> obj(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    private static String clip(String s, int n) {
        return s.length() > n ? s.substring(0, n) : s;
    }
}
