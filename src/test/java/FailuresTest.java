import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

// Bad input must fail the run with the file, the line and the original cause.
class FailuresTest {

    static final int THREADS = 4;
    static final long LIGHT_KG = 20_000L;
    static final String GOOD = Manifests.line("VESSEL_001", "DUA001-01", "EXPORT", LIGHT_KG);

    @TempDir
    Path dir;

    ManifestException failingRun() {
        return assertThrows(ManifestException.class, () -> new BatchTally(dir).tally(THREADS));
    }

    @Test
    void malformedLineReportsFileAndLine() throws Exception {
        Manifests.write(dir, "bad.log", GOOD, "VESSEL_001,DUA001-02,EXPORT,26000kg");
        ManifestException e = failingRun();
        assertTrue(e.getMessage().contains("bad.log line 2"), e.getMessage());
        assertInstanceOf(NumberFormatException.class, e.getCause());
        assertTrue(e.getCause().getMessage().contains("26000kg"), e.getCause().getMessage());
    }

    @Test
    void failedRunErrorNamesFileLineAndCause() throws Exception {
        Manifests.write(dir, "bad.log", GOOD, "VESSEL_001,DUA001-02,EXPORT,abc");
        List<String> lines = BatchTally.errorLines(failingRun());
        assertEquals(2, lines.size(), lines.toString());
        assertTrue(lines.get(0).startsWith("error: "), lines.get(0));
        assertTrue(lines.get(0).contains("bad.log line 2"), lines.get(0));
        assertEquals("  caused by: java.lang.NumberFormatException: For input string: \"abc\"",
                lines.get(1));
    }

    @Test
    void lineWithTooFewFieldsReportsFileAndLine() throws Exception {
        Manifests.write(dir, "bad.log", GOOD, "VESSEL_001,DUA001-02,EXPORT");
        ManifestException e = failingRun();
        assertTrue(e.getMessage().contains("bad.log line 2"), e.getMessage());
        assertTrue(e.getMessage().contains("expected 4 fields but found 3"), e.getMessage());
        assertNull(e.getCause());
    }

    @Test
    void nonNumericWeightKeepsNumberFormatCause() throws Exception {
        Manifests.write(dir, "bad.log", "VESSEL_001,DUA001-01,EXPORT,abc");
        assertInstanceOf(NumberFormatException.class, failingRun().getCause());
    }

    @Test
    void unknownTypeIsRejected() throws Exception {
        Manifests.write(dir, "bad.log", GOOD, "VESSEL_001,DUA001-02,TRANSHIPMENT,9000");
        String message = failingRun().getMessage();
        assertTrue(message.contains("bad.log line 2"), message);
        assertTrue(message.contains("TRANSHIPMENT"), message);
    }

    @Test
    void unreadableFileFailsTheRun() throws Exception {
        Files.createDirectory(dir.resolve("bad.log"));
        assertInstanceOf(IOException.class, failingRun().getCause());
    }

    @Test
    void workerFailureNamesTheCauseClass() throws Exception {
        Manifests.write(dir, "a.log", GOOD);
        BatchTally job = new BatchTally(dir) {
            @Override FileResult readFile(Path f) {
                throw new IllegalStateException("broken reader");
            }
        };
        ManifestException e = assertThrows(ManifestException.class, () -> job.tally(THREADS));
        assertTrue(e.getMessage().contains("worker failed with java.lang.IllegalStateException"),
                e.getMessage());
        assertInstanceOf(IllegalStateException.class, e.getCause());
    }

    @Test
    void oneBadFileAmongGoodFilesFailsTheRun() throws Exception {
        Manifests.write(dir, "a.log", GOOD);
        Manifests.write(dir, "b.log", "VESSEL_002,DUA002-01,EXPORT,abc");
        Manifests.write(dir, "c.log", GOOD);
        BatchTally job = new BatchTally(dir);
        assertThrows(ManifestException.class, () -> job.tally(THREADS));
        assertEquals(Map.of(), job.vesselTotals);
    }
}
