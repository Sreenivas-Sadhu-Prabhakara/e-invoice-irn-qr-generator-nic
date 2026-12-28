package openmsme.einv.domain;

import java.time.LocalDate;
import java.util.List;

/** The tool's data: settings, statutory figures and the document register. */
public final class Model {

    private Model() {
    }

    /**
     * The e-invoice supply types this tool makes. B2B is a sale to a registered business. RCMDOM and RCMIMP
     * are self-invoices the business issues for a reverse-charge purchase from an unregistered supplier in
     * India, or for an import of services (Notification 04/2026-Central Tax, from 1 January 2027).
     */
    public static final List<String> SUPPLY_TYPES = List.of("B2B", "RCMDOM", "RCMIMP");

    /**
     * GST rates (percent, in hundredths) a line may carry. shortcut: a fixed list, not a rate lookup; the rate
     * for each HSN is the operator's to check, and the IRP checks GstRt against its own list on upload.
     */
    public static final List<Integer> RATES = List.of(0, 10, 25, 100, 150, 300, 500, 600, 750, 1200, 1800, 2800, 4000);

    /** Unit quantity codes offered on a line; a service may leave the unit empty. Check against the current UQC list. */
    public static final List<String> UNITS = List.of("NOS", "PCS", "KGS", "GMS", "QTL", "TON", "MTS", "LTR", "KLR",
            "MTR", "SQM", "SQF", "BAG", "BOX", "BTL", "CTN", "DOZ", "PAC", "ROL", "SET", "UNT", "OTH");

    /** State code the tool writes for a supplier outside India (import of services). Unverified: see Irp. */
    public static final int FOREIGN = 96;

    /**
     * A party as it goes on the document. gstin is "" for an unregistered or foreign supplier. state is the GST
     * state code, or {@link #FOREIGN}.
     */
    public record Party(String gstin, String legalName, String tradeName, String addr1, String addr2, String loc,
            String pin, int state) {

        public boolean registered() {
            return !gstin.isEmpty();
        }

        public boolean blank() {
            return (gstin + legalName + tradeName + addr1 + addr2 + loc + pin).isBlank();
        }
    }

    /** highestTurnover and aato are paise, or null when the owner has not entered them. */
    public record Settings(Party business, Long highestTurnover, Long aato, String irpKeyPem) {

        public static Settings empty() {
            return new Settings(new Party("", "", "", "", "", "", "", 0), null, null, "");
        }
    }

    /** The statutory figures, editable because they change by notification. Money in paise. */
    public record Params(long eInvoiceThreshold, LocalDate thresholdFrom, long reportingAato, int reportingDays,
            int cancelHours, LocalDate schema12From, LocalDate rcmVoluntaryFrom, LocalDate rcmIrnFrom) {

        public static Params defaults() {
            return new Params(5_00_00_000_00L, LocalDate.of(2023, 8, 1), 10_00_00_000_00L, 30, 24,
                    LocalDate.of(2027, 1, 1), LocalDate.of(2026, 12, 15), LocalDate.of(2027, 1, 1));
        }
    }

    /** A line as issued. gross = quantity × price; taxable = gross less discount. */
    public record Line(String description, boolean service, String hsn, long qtyMilli, String unit, long pricePaise,
            long gross, long discount, long taxable, int rateBp, long cgst, long sgst, long igst) {

        public long total() {
            return taxable + cgst + sgst + igst;
        }
    }

    /** Something that happened to an issued document. Appended, never changed. */
    public record Event(String type, String at, String irn, String ackNo, String ackDt, String signedQr,
            boolean signatureVerified, String reason, String remark) {
    }

    /**
     * An issued document. supplyType is B2B, RCMDOM or RCMIMP; docType INV, CRN or DBN. For B2B the seller is
     * the business; for a self-invoice the buyer is. shipTo is null when goods go to the buyer's address.
     * country is the supplier's ISO country code on an import of services, else "". events only grows.
     */
    public record Document(int id, String supplyType, String docType, String number, String fy, LocalDate date,
            String recordedAt, Party seller, Party buyer, int pos, Party shipTo, String country, List<Line> lines,
            String refNumber, LocalDate refDate, String note, List<Event> events) {

        public boolean selfInvoice() {
            return !supplyType.equals("B2B");
        }

        /** Import of services is always inter-state; otherwise the supplier's state against the place of supply. */
        public boolean intra() {
            return !supplyType.equals("RCMIMP") && pos == seller.state();
        }

        public long taxableTotal() {
            return lines.stream().mapToLong(Line::taxable).sum();
        }

        public long cgst() {
            return lines.stream().mapToLong(Line::cgst).sum();
        }

        public long sgst() {
            return lines.stream().mapToLong(Line::sgst).sum();
        }

        public long igst() {
            return lines.stream().mapToLong(Line::igst).sum();
        }

        public long total() {
            return lines.stream().mapToLong(Line::total).sum();
        }

        public Event last(String type) {
            Event out = null;
            for (Event e : events) {
                if (e.type().equals(type)) {
                    out = e;
                }
            }
            return out;
        }

        public Event irn() {
            return last("IRN");
        }

        /** Cancelled on the IRP, or voided before it was ever reported. Its number stays used. */
        public boolean dead() {
            return last("CANCEL") != null || last("VOID") != null;
        }

        public String kindLabel() {
            if (selfInvoice()) {
                return supplyType.equals("RCMIMP") ? "Self-invoice, import of services" : "Self-invoice, reverse charge";
            }
            return switch (docType) {
                case "CRN" -> "Credit note";
                case "DBN" -> "Debit note";
                default -> "Tax invoice";
            };
        }
    }

    /** A finding on a document being prepared: error blocks issuing, warn does not. */
    public record Issue(String level, String text) {
    }

    /**
     * Whether the document needs an IRN: REQUIRED, OPTIONAL (the IRP takes it but the law does not yet ask),
     * NOT_REQUIRED or UNKNOWN, always with the rule it came from.
     */
    public record Applicability(String status, String reason) {

        public boolean goesToIrp() {
            return status.equals("REQUIRED") || status.equals("OPTIONAL");
        }
    }
}
