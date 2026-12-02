import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

// Repeated concurrent runs over the sample data must all give the figures in EXPECTED.txt.
// Uses only the API the original code also had, so the same test can be run against it.
class ConcurrencyTest {

    static final int RUNS = 50;
    static final int THREADS = 16;

    // Tagged so it can be left out with -DexcludedGroups=slow; it runs by default.
    @Tag("slow")
    @Test
    void repeatedConcurrentRunsMatchExpected() throws Exception {
        long[] expected = Manifests.expected();
        for (int run = 0; run < RUNS; run++) {
            BatchTally job = new BatchTally();
            long grand = job.tally(THREADS);
            String where = "run " + run;
            assertEquals(expected[0], grand, where + ": grand total");
            assertEquals(expected[1], job.overweightContainers, where + ": overweight containers");
            assertEquals(expected[2], job.warnings.size(), where + ": overweight flags");
        }
    }
}
