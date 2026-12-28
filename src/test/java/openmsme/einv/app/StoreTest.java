package openmsme.einv.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import openmsme.einv.domain.Book;
import openmsme.einv.domain.Fixtures;
import openmsme.einv.domain.Model.Document;
import openmsme.einv.domain.Model.Party;

/** The data file: a round trip keeps everything, a damaged file is refused, a refused change is undone. */
class StoreTest {

    @TempDir
    Path dir;

    private static void fill(Book b) {
        Book src = Fixtures.inNet();
        b.settings = src.settings;
        Book.Form f = Fixtures.sale("INV/1", Fixtures.TODAY, Fixtures.KA_BUYER, Fixtures.goods("82077010", "10", "NOS", "1234.50", "345", "18"));
        Party ship = new Party("", "Plant 2", "", "Plot 7", "", "Hosur", "635126", 33);
        Document d = Fixtures.issue(b, new Book.Form(f.supplyType(), f.docType(), f.number(), f.date(), f.party(), null, ship, "", "", null, "a note", f.lines(), null), Fixtures.TODAY);
        b.recordIrn(d.id(), Fixtures.replyFor(d, "2026-12-28 10:30:00"), Fixtures.NOW);
        LocalDate jan = LocalDate.of(2027, 1, 4);
        Fixtures.issue(b, Fixtures.selfImport("SI/1", jan, "US", Fixtures.service("997331", "1", "84000", "18")), jan);
    }

    @Test
    void roundTripKeepsTheRegister() throws IOException {
        Path f = dir.resolve("data.json");
        Store s = Store.open(f);
        s.update(StoreTest::fill);
        Store again = Store.open(f);
        Book one = s.read(b -> b);
        Book two = again.read(b -> b);
        assertEquals(Codec.book(one).toString(), Codec.book(two).toString());
        assertEquals("IRN", again.read(b -> b.status(b.doc(1))));
        assertEquals("US", again.read(b -> b.doc(2).country()));
        assertEquals("Hosur", again.read(b -> b.doc(1).shipTo().loc()));
        if (!System.getProperty("os.name").startsWith("Windows")) {
            assertEquals("rw-------", java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(f)));
        }
    }

    @Test
    void anEmptyOrCutOffFileIsRefusedNotOpenedAsEmpty() throws IOException {
        Path f = dir.resolve("data.json");
        Files.writeString(f, "");
        assertTrue(assertThrows(IOException.class, () -> Store.open(f)).getMessage().contains("is empty"));
        Store s = Store.open(dir.resolve("ok.json"));
        s.update(StoreTest::fill);
        String full = Files.readString(dir.resolve("ok.json"));
        Files.writeString(f, full.substring(0, full.length() / 2));
        assertThrows(IOException.class, () -> Store.open(f));
        Files.writeString(f, "{\"format\":\"something-else/1\"}");
        assertThrows(IOException.class, () -> Store.open(f));
        assertEquals(full, Files.readString(dir.resolve("ok.json")));
    }

    @Test
    void aRefusedChangeLeavesMemoryAndDiskAsTheyWere() throws IOException {
        Path f = dir.resolve("data.json");
        Store s = Store.open(f);
        s.update(StoreTest::fill);
        String before = Files.readString(f);
        assertThrows(IllegalStateException.class, () -> s.update(b -> {
            b.recordVoid(2, "test", Fixtures.NOW);
            b.recordVoid(2, "again", Fixtures.NOW);
        }));
        assertEquals(before, Files.readString(f));
        boolean live = s.read(b -> !b.doc(2).dead());
        assertTrue(live);
    }
}
