import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

// Command-line arguments are checked before any work starts, and commands return exit codes.
class CommandLineTest {

    static final int FALLBACK = 7;
    static final long LIGHT_KG = 20_000L;

    @TempDir
    Path dir;

    @Test
    void missingArgumentUsesFallback() {
        assertEquals(FALLBACK, BatchTally.countArg(new String[] {"stress"}, 1, FALLBACK));
    }

    @Test
    void wholeNumberIsAccepted() {
        assertEquals(1, BatchTally.countArg(new String[] {"stress", "1"}, 1, FALLBACK));
    }

    @Test
    void nonNumericArgumentIsRejected() {
        UsageException e = assertThrows(UsageException.class,
                () -> BatchTally.countArg(new String[] {"stress", "abc"}, 1, FALLBACK));
        assertEquals("not a whole number: abc", e.getMessage());
    }

    @Test
    void argumentBelowOneIsRejected() {
        UsageException e = assertThrows(UsageException.class,
                () -> BatchTally.countArg(new String[] {"stress", "5", "0"}, 2, FALLBACK));
        assertEquals("must be at least 1: 0", e.getMessage());
    }

    @Test
    void badStressArgumentsGiveUsageExitCode() throws Exception {
        String[] nonNumeric = {"stress", "abc"};
        String[] zeroThreads = {"stress", "5", "0"};
        assertEquals(BatchTally.EXIT_USAGE, BatchTally.stressCommand(nonNumeric));
        assertEquals(BatchTally.EXIT_USAGE, BatchTally.stressCommand(zeroThreads));
    }

    @Test
    void tallyRejectsFewerThanOneThread() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new BatchTally(dir).tally(0));
        assertTrue(e.getMessage().contains("at least 1"), e.getMessage());
    }

    @Test
    void successfulRunReturnsExitOk() throws Exception {
        Manifests.write(dir, "a.log",
                Manifests.line("VESSEL_001", "DUA001-01", "EXPORT", LIGHT_KG));
        assertEquals(BatchTally.EXIT_OK,
                BatchTally.reportFailure(() -> new BatchTally(dir).runOnce()));
    }

    @Test
    void failedRunReturnsExitFailure() throws Exception {
        Manifests.write(dir, "a.log", "VESSEL_001,DUA001-01,EXPORT,abc");
        assertEquals(BatchTally.EXIT_FAILURE,
                BatchTally.reportFailure(() -> new BatchTally(dir).runOnce()));
    }
}
