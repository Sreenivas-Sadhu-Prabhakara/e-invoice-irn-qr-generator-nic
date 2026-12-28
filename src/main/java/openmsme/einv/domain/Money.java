package openmsme.einv.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Money is whole paise in a {@code long}; quantities are thousandths of the unit in a {@code long}; GST rates
 * are hundredths of a percent in an {@code int}. No binary float ever touches any of them. Every rounding is
 * half up (0.5 paisa goes up), done once per line and separately for each tax head.
 */
public final class Money {

    private Money() {
    }

    /** Rupees as typed ("1,23,456.50", "123,456.50", "2350") to paise. More than two decimals is refused, not rounded. */
    public static long parseRupees(String raw, String what) {
        BigDecimal v = decimal(raw, what);
        if (v.stripTrailingZeros().scale() > 2) {
            throw new IllegalArgumentException(what + " has more than two decimals (paise): " + raw);
        }
        return v.movePointRight(2).setScale(0, RoundingMode.UNNECESSARY).longValueExact();
    }

    /** A quantity as typed to thousandths. More than three decimals is refused. */
    public static long parseQty(String raw, String what) {
        BigDecimal v = decimal(raw, what);
        if (v.stripTrailingZeros().scale() > 3) {
            throw new IllegalArgumentException(what + " has more than three decimals: " + raw);
        }
        return v.movePointRight(3).setScale(0, RoundingMode.UNNECESSARY).longValueExact();
    }

    /** A GST rate typed as a percent ("18", "0.25") to hundredths of a percent. */
    public static int parseRate(String raw, String what) {
        BigDecimal v = decimal(raw, what);
        if (v.stripTrailingZeros().scale() > 2) {
            throw new IllegalArgumentException(what + " has more than two decimals: " + raw);
        }
        if (v.compareTo(BigDecimal.valueOf(100)) > 0) {
            throw new IllegalArgumentException(what + " is above 100%: " + raw);
        }
        return v.movePointRight(2).setScale(0, RoundingMode.UNNECESSARY).intValueExact();
    }

    // Indian grouping 1,23,45,678 or international 12,345,678; anything else with a comma is refused.
    private static final String INDIAN = "[0-9]{1,2}(,[0-9]{2})*,[0-9]{3}";
    private static final String INTERNATIONAL = "[0-9]{1,3}(,[0-9]{3})+";

    private static BigDecimal decimal(String raw, String what) {
        String s = raw == null ? "" : raw.trim().replaceFirst("^(₹|Rs\\.?|INR)\\s*", "").trim();
        if (s.isEmpty()) {
            throw new IllegalArgumentException(what + " is empty");
        }
        if (s.contains(",")) {
            int dot = s.indexOf('.');
            String whole = dot < 0 ? s : s.substring(0, dot);
            String frac = dot < 0 ? "" : s.substring(dot);
            if (frac.contains(",") || !(whole.matches(INDIAN) || whole.matches(INTERNATIONAL))) {
                throw new IllegalArgumentException(what + " '" + raw + "' is not a number this tool reads: use a dot for"
                        + " decimals, and commas only between groups of thousands (1,00,000 or 100,000)");
            }
            s = whole.replace(",", "") + frac;
        }
        if (!s.matches("[0-9]+(\\.[0-9]+)?|\\.[0-9]+")) {
            throw new IllegalArgumentException(what + " is not a number: " + raw + (s.startsWith("-") ? " (it cannot be negative)" : ""));
        }
        BigDecimal v = new BigDecimal(s);
        if (v.compareTo(new BigDecimal("1e13")) > 0) {
            throw new IllegalArgumentException(what + " is too large: " + raw);
        }
        return v;
    }

    /** Paise as a plain decimal with two places, the form the IRP file uses. */
    public static BigDecimal decimal(long paise) {
        return BigDecimal.valueOf(paise, 2);
    }

    /** Paise as "1,23,456.50" in the Indian grouping. */
    public static String inr(long paise) {
        String sign = paise < 0 ? "-" : "";
        long a = Math.abs(paise);
        String whole = Long.toString(a / 100);
        String frac = String.format("%02d", a % 100);
        StringBuilder b = new StringBuilder();
        int n = whole.length();
        if (n <= 3) {
            b.append(whole);
        } else {
            String head = whole.substring(0, n - 3);
            for (int i = 0; i < head.length(); i++) {
                if (i > 0 && (head.length() - i) % 2 == 0) {
                    b.append(',');
                }
                b.append(head.charAt(i));
            }
            b.append(',').append(whole.substring(n - 3));
        }
        return sign + b + "." + frac;
    }

    /** Thousandths as a decimal without trailing zeros: 12500 is "12.5". */
    public static String qty(long milli) {
        BigDecimal v = BigDecimal.valueOf(milli, 3).stripTrailingZeros();
        return v.scale() < 0 ? v.setScale(0).toPlainString() : v.toPlainString();
    }

    /** Value of a line before discount: quantity × price per unit, rounded half up to the paisa. */
    public static long lineValue(long qtyMilli, long pricePaise) {
        return BigDecimal.valueOf(qtyMilli).multiply(BigDecimal.valueOf(pricePaise))
                .divide(BigDecimal.valueOf(1000), 0, RoundingMode.HALF_UP).longValueExact();
    }

    /**
     * Tax on a taxable value at {@code rateBp} hundredths of a percent, divided by {@code parts} (1 for IGST,
     * 2 for each of CGST and SGST), rounded half up.
     */
    public static long tax(long taxablePaise, int rateBp, int parts) {
        return BigDecimal.valueOf(taxablePaise).multiply(BigDecimal.valueOf(rateBp))
                .divide(BigDecimal.valueOf(10000L * parts), 0, RoundingMode.HALF_UP).longValueExact();
    }

    /** A rate in hundredths of a percent as "5", "0.25", "18". */
    public static String rate(int bp) {
        BigDecimal v = BigDecimal.valueOf(bp, 2).stripTrailingZeros();
        return v.scale() < 0 ? v.setScale(0).toPlainString() : v.toPlainString();
    }
}
