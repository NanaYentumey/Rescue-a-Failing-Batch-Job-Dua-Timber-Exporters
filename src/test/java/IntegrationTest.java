import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

// End-to-end checks: readers are always closed and the run command keeps its wording.
// The reader counters are static, so each test compares the change during its own run.
class IntegrationTest {

    static final int THREADS = 8;
    static final long LIGHT_KG = 20_000L;
    static final String GOOD = Manifests.line("VESSEL_001", "DUA001-01", "EXPORT", LIGHT_KG);

    @TempDir
    Path dir;

    @Test
    void everyReaderIsClosedAfterSuccessfulRun() throws Exception {
        int opened = BatchTally.READERS_OPENED.get();
        int closed = BatchTally.READERS_CLOSED.get();
        int files = Manifests.sampleLogFiles().size();
        new BatchTally(Manifests.SAMPLE_DATA).tally(THREADS);
        assertEquals(files, BatchTally.READERS_OPENED.get() - opened);
        assertEquals(files, BatchTally.READERS_CLOSED.get() - closed);
    }

    @Test
    void everyReaderIsClosedAfterFailedRun() throws Exception {
        Manifests.write(dir, "a.log", GOOD);
        Manifests.write(dir, "b.log", "VESSEL_002,DUA002-01,EXPORT");
        int opened = BatchTally.READERS_OPENED.get();
        int closed = BatchTally.READERS_CLOSED.get();
        assertThrows(ManifestException.class, () -> new BatchTally(dir).tally(THREADS));
        assertEquals(BatchTally.READERS_OPENED.get() - opened,
                BatchTally.READERS_CLOSED.get() - closed);
    }

    // a.log is collected first and read in full; bad.log is a directory, so it is never opened.
    // Only a.log counts as opened, and it is closed.
    @Test
    void everyReaderIsClosedAfterUnreadableFile() throws Exception {
        Manifests.write(dir, "a.log", GOOD);
        Files.createDirectory(dir.resolve("bad.log"));
        int opened = BatchTally.READERS_OPENED.get();
        int closed = BatchTally.READERS_CLOSED.get();
        assertThrows(ManifestException.class, () -> new BatchTally(dir).tally(THREADS));
        assertEquals(1, BatchTally.READERS_OPENED.get() - opened);
        assertEquals(1, BatchTally.READERS_CLOSED.get() - closed);
    }

    @Test
    void runCommandPrintsExistingWording() throws Exception {
        long[] expected = Manifests.expected();
        String[] lines = captureRun().split("\\R");
        int vessels = Manifests.sampleVesselCount();
        assertEquals(vessels + " vessels loaded, " + expected[0] + " kg in total.", lines[0]);
        assertEquals(expected[1] + " containers over their legal limit, for example:", lines[1]);
    }

    static String captureRun() throws Exception {
        PrintStream original = System.out;
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        System.setOut(new PrintStream(buffer, true, StandardCharsets.UTF_8));
        try {
            new BatchTally().runOnce();
        } finally {
            System.setOut(original);
        }
        return buffer.toString(StandardCharsets.UTF_8);
    }
}
