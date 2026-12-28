package openmsme.einv.domain;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * A minimal PDF 1.4 writer: A4 pages, the standard Helvetica and Helvetica-Bold fonts (WinAnsi, so Latin
 * characters only), text, lines and filled rectangles. Coordinates are points from the TOP-left corner.
 * Content streams are left uncompressed so the text can be checked in tests.
 */
public final class Pdf {

    public static final double W = 595.28;
    public static final double H = 841.89;

    private final List<StringBuilder> pages = new ArrayList<>();
    private StringBuilder cur;

    public Pdf() {
        newPage();
    }

    public void newPage() {
        cur = new StringBuilder();
        pages.add(cur);
    }

    public int pageCount() {
        return pages.size();
    }

    /** Draws on an earlier page (for "page n of N"). */
    public void onPage(int index) {
        cur = pages.get(index);
    }

    private static String n(double v) {
        return String.format(Locale.ROOT, "%.2f", v);
    }

    public void color(double r, double g, double b) {
        cur.append(n(r)).append(' ').append(n(g)).append(' ').append(n(b)).append(" rg ")
                .append(n(r)).append(' ').append(n(g)).append(' ').append(n(b)).append(" RG\n");
    }

    public void text(double x, double y, double size, boolean bold, String s) {
        cur.append("BT /").append(bold ? "F2 " : "F1 ").append(n(size)).append(" Tf ").append(n(x)).append(' ')
                .append(n(H - y)).append(" Td (").append(escape(s)).append(") Tj ET\n");
    }

    public void textRight(double xRight, double y, double size, boolean bold, String s) {
        text(xRight - width(s, size, bold), y, size, bold, s);
    }

    public void line(double x1, double y1, double x2, double y2, double w) {
        cur.append(n(w)).append(" w ").append(n(x1)).append(' ').append(n(H - y1)).append(" m ").append(n(x2)).append(' ')
                .append(n(H - y2)).append(" l S\n");
    }

    public void box(double x, double y, double w, double h, double lineWidth) {
        cur.append(n(lineWidth)).append(" w ").append(n(x)).append(' ').append(n(H - y - h)).append(' ').append(n(w)).append(' ')
                .append(n(h)).append(" re S\n");
    }

    /** Draws a QR symbol, quiet zone included, as filled squares with its top-left corner at (x, y). */
    public void qr(Qr q, double x, double y, double size) {
        int quiet = 4;
        double m = size / (q.size + 2 * quiet);
        StringBuilder b = new StringBuilder("0 0 0 rg\n");
        for (int row = 0; row < q.size; row++) {
            int col = 0;
            while (col < q.size) {
                if (!q.dark(col, row)) {
                    col++;
                    continue;
                }
                int start = col;
                while (col < q.size && q.dark(col, row)) {
                    col++;
                }
                b.append(n(x + (start + quiet) * m)).append(' ').append(n(H - y - (row + quiet + 1) * m)).append(' ')
                        .append(n((col - start) * m)).append(' ').append(n(m)).append(" re\n");
            }
        }
        cur.append(b).append("f\n");
    }

    static String escape(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' || c == '(' || c == ')') {
                b.append('\\').append(c);
            } else if (c < 0x20 || (c > 0x7E && c < 0xA0) || c > 0xFF) {
                b.append('?'); // never reached for user text: Book refuses such characters at entry
            } else {
                b.append(c);
            }
        }
        return b.toString();
    }

    // Helvetica advance widths (per 1000 em) for ASCII 32..126, from the standard AFM.
    private static final int[] HELV = {278, 278, 355, 556, 556, 889, 667, 191, 333, 333, 389, 584, 278, 333, 278, 278,
        556, 556, 556, 556, 556, 556, 556, 556, 556, 556, 278, 278, 584, 584, 584, 556, 1015, 667, 667, 722, 722, 667,
        611, 778, 722, 278, 500, 667, 556, 833, 722, 778, 667, 778, 722, 667, 611, 722, 667, 944, 667, 667, 611, 278,
        278, 278, 469, 556, 333, 556, 556, 500, 556, 556, 278, 556, 556, 222, 222, 500, 222, 833, 556, 556, 556, 556,
        333, 500, 278, 556, 500, 722, 500, 500, 500, 334, 260, 334, 584};

    /**
     * Width of a string in points. shortcut: bold is taken as regular widened by 10% and accented letters as 611,
     * which over-estimates slightly; wrapping is then early, never past the column.
     */
    public static double width(String s, double size, boolean bold) {
        double w = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            w += c >= 32 && c <= 126 ? HELV[c - 32] : 611;
        }
        return w * size / 1000 * (bold ? 1.1 : 1);
    }

    /** Splits text into lines no wider than maxWidth, breaking at spaces, or inside a word that is too long. */
    public static List<String> wrap(String s, double maxWidth, double size, boolean bold) {
        List<String> out = new ArrayList<>();
        String line = "";
        for (String word : s.trim().split("\\s+")) {
            String tryLine = line.isEmpty() ? word : line + " " + word;
            if (width(tryLine, size, bold) <= maxWidth) {
                line = tryLine;
                continue;
            }
            if (!line.isEmpty()) {
                out.add(line);
            }
            line = word;
            while (width(line, size, bold) > maxWidth) {
                int k = line.length() - 1;
                while (k > 1 && width(line.substring(0, k), size, bold) > maxWidth) {
                    k--;
                }
                out.add(line.substring(0, k));
                line = line.substring(k);
            }
        }
        if (!line.isEmpty() || out.isEmpty()) {
            out.add(line);
        }
        return out;
    }

    public byte[] bytes() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        List<Integer> offsets = new ArrayList<>();
        write(out, "%PDF-1.4\n%\u00e2\u00e3\u00cf\u00d3\n");
        int objects = 4 + 2 * pages.size();
        StringBuilder kids = new StringBuilder();
        for (int i = 0; i < pages.size(); i++) {
            kids.append(5 + 2 * i).append(" 0 R ");
        }
        List<String> bodies = new ArrayList<>();
        bodies.add("<< /Type /Catalog /Pages 2 0 R >>");
        bodies.add("<< /Type /Pages /Kids [" + kids.toString().trim() + "] /Count " + pages.size() + " >>");
        bodies.add("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>");
        bodies.add("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold /Encoding /WinAnsiEncoding >>");
        for (int i = 0; i < pages.size(); i++) {
            bodies.add("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 " + n(W) + " " + n(H) + "] /Resources << /Font << /F1 3 0 R /F2 4 0 R >> >> /Contents "
                    + (6 + 2 * i) + " 0 R >>");
            byte[] content = pages.get(i).toString().getBytes(StandardCharsets.ISO_8859_1);
            bodies.add("<< /Length " + content.length + " >>\nstream\n" + new String(content, StandardCharsets.ISO_8859_1) + "\nendstream");
        }
        for (int i = 0; i < objects; i++) {
            offsets.add(out.size());
            write(out, (i + 1) + " 0 obj\n" + bodies.get(i) + "\nendobj\n");
        }
        int xref = out.size();
        StringBuilder x = new StringBuilder("xref\n0 " + (objects + 1) + "\n0000000000 65535 f \n");
        for (int off : offsets) {
            x.append(String.format(Locale.ROOT, "%010d 00000 n \n", off));
        }
        x.append("trailer\n<< /Size ").append(objects + 1).append(" /Root 1 0 R >>\nstartxref\n").append(xref).append("\n%%EOF\n");
        write(out, x.toString());
        return out.toByteArray();
    }

    private static void write(ByteArrayOutputStream out, String s) {
        out.writeBytes(s.getBytes(StandardCharsets.ISO_8859_1));
    }
}
