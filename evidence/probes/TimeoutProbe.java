import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

// Baseline probe for the unmodified starter BatchTally.
// Delays the last file (by sorted name) for 65 seconds, longer than the starter's one-minute
// awaitTermination, then runs tally(1) and prints how far the returned total is short.
// Uses only package-private members of the starter. Not expected to compile after the first fix.
// Usage: java -cp "target/classes;target/probes" TimeoutProbe
public class TimeoutProbe {

    static final long DELAY_MS = 65_000;

    public static void main(String[] args) throws Exception {
        List<Path> files = BatchTally.listData();
        Path last = files.get(files.size() - 1);
        String[] e = Files.readString(BatchTally.DATA.resolve("EXPECTED.txt")).trim().split(",");
        long expGrand = Long.parseLong(e[0]);
        long lastTotal = fileTotal(last);

        BatchTally job = new BatchTally() {
            @Override
            void processFile(Path f) {
                if (f.equals(last)) {
                    sleep();
                }
                super.processFile(f);
            }
        };
        long start = System.nanoTime();
        long grand = job.tally(1);
        long seconds = (System.nanoTime() - start) / 1_000_000_000L;

        System.out.println("TimeoutProbe: tally(1) on " + files.size() + " files, last file "
                + last.getFileName() + " delayed " + DELAY_MS / 1000 + " s");
        System.out.println("tally returned after " + seconds + " s with no error");
        System.out.println("vessels reported: " + job.totals.size() + " (files: " + files.size() + ")");
        System.out.println("returned grand total: " + grand);
        System.out.println("expected grand total: " + expGrand);
        System.out.println("difference: " + (expGrand - grand));
        System.out.println("last file true total (read separately): " + lastTotal);
        // The delayed worker is still sleeping; exit without waiting for it.
        System.exit(0);
    }

    static void sleep() {
        try {
            Thread.sleep(DELAY_MS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    static long fileTotal(Path f) throws Exception {
        long sum = 0;
        for (String line : Files.readAllLines(f)) {
            sum += Long.parseLong(line.split(",")[3]);
        }
        return sum;
    }
}
