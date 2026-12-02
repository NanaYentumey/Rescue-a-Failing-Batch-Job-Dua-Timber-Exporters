import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

// The legal limits: a container exactly at its limit passes, one kilogram over is flagged.
class LimitsTest {

    static final long DOMESTIC_LIMIT = 28_000L;
    static final long EXPORT_LIMIT = 26_000L;
    static final long BETWEEN_LIMITS = 27_000L;
    static final String VESSEL = "VESSEL_001";
    static final String ID = "DUA001-01";

    @TempDir
    Path dir;

    BatchTally tallyOne(String type, long kg) throws Exception {
        Manifests.write(dir, "one.log", Manifests.line(VESSEL, ID, type, kg));
        BatchTally job = new BatchTally(dir);
        job.tally(1);
        return job;
    }

    @Test
    void domesticAtLimitIsNotFlagged() throws Exception {
        BatchTally job = tallyOne("DOMESTIC", DOMESTIC_LIMIT);
        assertEquals(0, job.overweightContainers);
        assertEquals(List.of(), job.warnings);
    }

    @Test
    void domesticOverLimitIsFlagged() throws Exception {
        BatchTally job = tallyOne("DOMESTIC", DOMESTIC_LIMIT + 1);
        assertEquals(1, job.overweightContainers);
        assertEquals(
                List.of("Overweight: DUA001-01 on VESSEL_001, 28001 kg (domestic limit 28000)"),
                job.warnings);
    }

    @Test
    void exportAtLimitIsNotFlagged() throws Exception {
        BatchTally job = tallyOne("EXPORT", EXPORT_LIMIT);
        assertEquals(0, job.overweightContainers);
        assertEquals(List.of(), job.warnings);
    }

    @Test
    void exportOverLimitIsFlagged() throws Exception {
        BatchTally job = tallyOne("EXPORT", EXPORT_LIMIT + 1);
        assertEquals(1, job.overweightContainers);
        assertEquals(List.of("Overweight: DUA001-01 on VESSEL_001, 26001 kg (export limit 26000)"),
                job.warnings);
    }

    @Test
    void weightBetweenLimitsIsFlaggedOnlyForExport() throws Exception {
        assertEquals(0, tallyOne("DOMESTIC", BETWEEN_LIMITS).overweightContainers);
        assertEquals(List.of("Overweight: DUA001-01 on VESSEL_001, 27000 kg (export limit 26000)"),
                tallyOne("EXPORT", BETWEEN_LIMITS).warnings);
    }
}
