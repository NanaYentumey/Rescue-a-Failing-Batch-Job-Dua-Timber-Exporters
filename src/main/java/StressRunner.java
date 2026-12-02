import java.io.IOException;
import java.nio.file.Files;
import java.util.List;

// The stress command: runs the tally many times and compares each result with
// data/EXPECTED.txt. A test harness for the tally, not part of it.
final class StressRunner {

    static final int DEFAULT_STRESS_RUNS = 200;
    static final int DEFAULT_STRESS_THREADS = 16;
    // The stress command prints at most this many per-run lines.
    static final int STRESS_LINES_SHOWN = 10;
    // Extra indent for the cause lines under a failed run line.
    static final String CAUSE_INDENT = "  ";

    private StressRunner() {
    }

    // Counts wrong and failed runs, and how many per-run lines have been printed so far.
    // Used by the calling thread only.
    static final class StressTally {
        int wrong;
        int crashedRuns;
        int printed;

        // True while fewer than STRESS_LINES_SHOWN per-run lines have been printed.
        boolean shouldPrintNext() {
            return printed++ < STRESS_LINES_SHOWN;
        }
    }

    static void stress(int runs, int threads) throws IOException {
        long[] expected = readExpected();
        BatchTally.READERS_OPENED.set(0);
        BatchTally.READERS_CLOSED.set(0);
        StressTally tally = new StressTally();
        for (int i = 0; i < runs; i++) {
            stressRun(i, threads, expected, tally);
        }
        System.out.println("--- " + runs + " runs on " + threads + " threads: " + tally.wrong
                + " wrong, " + tally.crashedRuns + " with a crashed worker, "
                + (runs - tally.wrong) + " correct");
        System.out.println("--- log readers opened: " + BatchTally.READERS_OPENED.get()
                + ", closed: " + BatchTally.READERS_CLOSED.get());
    }

    // EXPECTED.txt holds: grand total, overweight containers, overweight flags.
    static long[] readExpected() throws IOException {
        String[] e = Files.readString(BatchTally.DATA.resolve(DataGenerator.EXPECTED_FILE))
                .trim().split(",");
        return new long[] {Long.parseLong(e[0]), Long.parseLong(e[1]), Long.parseLong(e[2])};
    }

    static void stressRun(int run, int threads, long[] expected, StressTally tally)
            throws IOException {
        BatchTally job = new BatchTally();
        long grand;
        try {
            grand = job.tally(threads);
        } catch (ManifestException ex) {
            // Stress measures failures rather than stopping at the first one. With submit() a
            // worker failure reaches the caller here, so the run is counted as wrong and with
            // a crashed worker, and it appears in the summary line.
            tally.wrong++;
            tally.crashedRuns++;
            if (tally.shouldPrintNext()) {
                printFailure(run, ex);
            }
            return;
        }
        recordRun(run, grand, job, expected, tally);
    }

    // The failure message on the run line, then each cause from errorLines, indented.
    static void printFailure(int run, ManifestException ex) {
        List<String> lines = BatchTally.errorLines(ex);
        System.out.println("run " + run + ": failed, a worker thread crashed: " + ex.getMessage());
        lines.subList(1, lines.size()).forEach(line -> System.out.println(CAUSE_INDENT + line));
    }

    // A run that finished is either correct or wrong. Failed runs are counted in stressRun.
    static void recordRun(int run, long grand, BatchTally job, long[] expected,
            StressTally tally) {
        boolean bad = grand != expected[0] || job.overweightContainers != expected[1]
                || job.warnings.size() != expected[2];
        if (!bad) {
            return;
        }
        tally.wrong++;
        if (tally.shouldPrintNext()) {
            System.out.println("run " + run + ": grand " + grand + " (expected " + expected[0]
                    + "), overweight containers " + job.overweightContainers + " (expected "
                    + expected[1] + "), overweight flags " + job.warnings.size() + " (expected "
                    + expected[2] + ")");
        }
    }
}
