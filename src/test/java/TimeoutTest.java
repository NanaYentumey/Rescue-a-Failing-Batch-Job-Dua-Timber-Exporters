import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

// One limit covers the whole run. A run that is not finished in time fails with a timeout.
class TimeoutTest {

    static final Duration SHORT_LIMIT = Duration.ofSeconds(1);
    static final String SHORT_LIMIT_TEXT = "1 s limit for the run";
    // Ten times the limit, so the slow file cannot finish in time even on a loaded machine.
    static final Duration SLOW_FILE_SLEEP = Duration.ofSeconds(10);
    // The slow run must end soon after the limit (four times it), not after the sleep.
    static final Duration PROMPT_RETURN = Duration.ofSeconds(4);
    static final Duration RUN_LIMIT = Duration.ofSeconds(1);
    // Each file alone uses 0.75 of the limit; the two together need 1.5 times it.
    static final Duration PER_FILE_SLEEP = Duration.ofMillis(750);
    static final int THREADS = 2;
    static final int ONE_THREAD = 1;
    static final long LIGHT_KG = 20_000L;

    @TempDir
    Path dir;

    // A tally whose readFile sleeps first for every file accepted by the test.
    static BatchTally sleepingTally(Path dir, Duration limit, String slowFile, Duration sleep) {
        return new BatchTally(dir, limit) {
            @Override
            FileResult readFile(Path f) {
                if (slowFile == null || f.getFileName().toString().equals(slowFile)) {
                    sleep(sleep);
                }
                return super.readFile(f);
            }
        };
    }

    static void sleep(Duration d) {
        try {
            Thread.sleep(d.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while sleeping", e);
        }
    }

    void writeTwoFiles() throws Exception {
        Manifests.write(dir, "a.log", Manifests.line("VESSEL_001", "DUA001-01", "EXPORT",
                LIGHT_KG));
        Manifests.write(dir, "b.log", Manifests.line("VESSEL_002", "DUA002-01", "EXPORT",
                LIGHT_KG));
    }

    @Test
    void slowFileFailsTheRunWithTimeout() throws Exception {
        writeTwoFiles();
        BatchTally job = sleepingTally(dir, SHORT_LIMIT, "b.log", SLOW_FILE_SLEEP);
        long start = System.nanoTime();
        ManifestException e = assertThrows(ManifestException.class, () -> job.tally(THREADS));
        Duration took = Duration.ofNanos(System.nanoTime() - start);
        assertInstanceOf(TimeoutException.class, e.getCause());
        assertTrue(e.getMessage().contains("b.log"), e.getMessage());
        assertTrue(e.getMessage().contains(SHORT_LIMIT_TEXT), e.getMessage());
        assertTrue(took.compareTo(PROMPT_RETURN) < 0, "took " + took);
    }

    @Test
    void totalWaitIsBoundedAcrossFiles() throws Exception {
        writeTwoFiles();
        BatchTally job = sleepingTally(dir, RUN_LIMIT, null, PER_FILE_SLEEP);
        ManifestException e = assertThrows(ManifestException.class, () -> job.tally(ONE_THREAD));
        assertInstanceOf(TimeoutException.class, e.getCause());
        assertTrue(e.getMessage().contains("b.log"), e.getMessage());
    }
}
