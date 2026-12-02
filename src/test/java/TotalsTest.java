import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

// Totals and counts merge correctly across files and do not depend on the thread count.
class TotalsTest {

    static final int THREADS = 4;
    static final int MANY_THREADS = 16;
    static final long LIGHT = 20_000L;
    static final long HEAVY = 27_000L;

    @TempDir
    Path dir;

    @Test
    void emptyDirectoryGivesEmptyResult() throws Exception {
        BatchTally job = new BatchTally(dir);
        assertEquals(0, job.tally(THREADS));
        assertEquals(Map.of(), job.vesselTotals);
    }

    @Test
    void sameVesselInTwoFilesIsSummed() throws Exception {
        Manifests.write(dir, "a.log", Manifests.line("VESSEL_001", "DUA001-01", "EXPORT", LIGHT));
        Manifests.write(dir, "b.log", Manifests.line("VESSEL_001", "DUA001-02", "DOMESTIC", HEAVY));
        BatchTally job = new BatchTally(dir);
        job.tally(THREADS);
        assertEquals(Map.of("VESSEL_001", LIGHT + HEAVY), job.vesselTotals);
    }

    @Test
    void summaryOrdersVesselsByOverweightCount() throws Exception {
        Manifests.write(dir, "a.log", heavy("VESSEL_C", 1));
        Manifests.write(dir, "b.log", heavy("VESSEL_B", 2));
        Manifests.write(dir, "c.log", heavy("VESSEL_A", 2));
        BatchTally job = new BatchTally(dir);
        job.tally(THREADS);
        List<String> order = BatchTally
                .topOverweight(job.overweightByVessel, BatchTally.SUMMARY_LIMIT)
                .stream().map(Map.Entry::getKey).toList();
        assertEquals(List.of("VESSEL_A", "VESSEL_B", "VESSEL_C"), order);
    }

    @Test
    void oneThreadAndManyThreadsAgree() throws Exception {
        assertEquals(snapshot(1), snapshot(MANY_THREADS));
    }

    static String[] heavy(String vessel, int count) {
        String[] lines = new String[count];
        for (int i = 0; i < count; i++) {
            lines[i] = Manifests.line(vessel, vessel + "-" + i, "EXPORT", HEAVY);
        }
        return lines;
    }

    record Snapshot(long grand, Map<String, Long> totals, long overweight, List<String> warnings,
            Map<String, Long> overweightByVessel) {
    }

    static Snapshot snapshot(int threads) throws Exception {
        BatchTally job = new BatchTally(Manifests.SAMPLE_DATA);
        long grand = job.tally(threads);
        return new Snapshot(grand, job.vesselTotals, job.overweightContainers, job.warnings,
                job.overweightByVessel);
    }
}
