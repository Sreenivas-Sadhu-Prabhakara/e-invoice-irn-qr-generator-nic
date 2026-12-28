package openmsme.einv.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Risk: arithmetic. Integer paise, half-up rounding per line and per head, and typed numbers read as typed. */
class MoneyTest {

    @Test
    void bothThousandsGroupingsAreRead() {
        assertEquals(1_00_000_00L, Money.parseRupees("1,00,000", "x"));
        assertEquals(1_00_000_00L, Money.parseRupees("100,000", "x"));
        assertEquals(12_34_56_789_50L, Money.parseRupees("12,34,56,789.50", "x"));
        assertEquals(12_345_678_00L, Money.parseRupees("12,345,678", "x"));
        assertEquals(2350_00L, Money.parseRupees("Rs 2350", "x"));
        assertEquals(2350_00L, Money.parseRupees("₹2,350.00", "x"));
    }

    @Test
    void aCommaThatIsNotAThousandsSeparatorIsRefusedAndQuoted() {
        for (String bad : new String[] {"1,5", "1,00,00", "80,50", "1,0000", "12,34.5", "1,000.5,0", ",100", "100,"}) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> Money.parseRupees(bad, "price"), bad);
            assertTrue(e.getMessage().contains("'" + bad + "'"), e.getMessage());
        }
        assertThrows(IllegalArgumentException.class, () -> Money.parseQty("1,5", "quantity"));
    }

    @Test
    void negativesExtraDecimalsAndJunkAreRefusedNotRounded() {
        assertThrows(IllegalArgumentException.class, () -> Money.parseRupees("-5", "x"));
        assertThrows(IllegalArgumentException.class, () -> Money.parseRupees("12.345", "x"));
        assertThrows(IllegalArgumentException.class, () -> Money.parseRupees("1e3", "x"));
        assertThrows(IllegalArgumentException.class, () -> Money.parseRupees("", "x"));
        assertThrows(IllegalArgumentException.class, () -> Money.parseQty("1.2345", "x"));
        assertThrows(IllegalArgumentException.class, () -> Money.parseRate("42949677.96", "x"));
        assertEquals(1800, Money.parseRate("18", "x"));
        assertEquals(25, Money.parseRate("0.25", "x"));
    }

    @Test
    void taxIsHalfUpToThePaisaOnEachHead() {
        assertEquals(876, Money.tax(35020, 500, 2)); // 2.5% of 350.20 = 8.755 -> 8.76
        assertEquals(1751, Money.tax(35020, 500, 1)); // 5% of 350.20 = 17.51
        assertEquals(1, Money.tax(10, 500, 1)); // 0.5 paisa goes up
        assertEquals(0, Money.tax(9, 500, 1));
        assertEquals(123438, Money.lineValue(12345, 9999)); // 12.345 x 99.99 = 1234.37655 -> 1234.38
        assertEquals("1,23,45,678.05", Money.inr(12_345_678_05L));
        assertEquals("999.00", Money.inr(999_00));
        assertEquals("12.5", Money.qty(12500));
        assertEquals("0.25", Money.rate(25));
    }
}
