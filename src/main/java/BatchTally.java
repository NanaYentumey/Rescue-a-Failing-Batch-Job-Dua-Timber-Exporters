import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

// Dua Timber Exporters: daily manifest tally.
// Reads the port's manifest files, one per vessel, totals the weight loaded on each
// vessel, and flags every container over its legal limit before the ship sails.
// Domestic and export consignments have different limits.
public class BatchTally {

    static final int FILES = 150;
    static final int RECORDS_PER_FILE = 60;
    static final Path DATA = Paths.get("data");
    static final String EXPECTED_FILE = "EXPECTED.txt";

    static final int FIELD_COUNT = 4;
    // Limit for one whole run, not for each file.
    static final long TIMEOUT_SECONDS = 60;
    static final long MILLIS_PER_SECOND = 1_000L;
    static final long DOMESTIC_LIMIT_KG = 28_000L;
    static final long EXPORT_LIMIT_KG = 26_000L;
    static final int SUMMARY_LIMIT = 5;

    // Thread count used by the run and summary commands.
    static final int RUN_THREADS = 8;
    // Number of example flags the run command prints.
    static final int EXAMPLE_FLAGS = 5;
    static final int DEFAULT_STRESS_RUNS = 200;
    static final int DEFAULT_STRESS_THREADS = 16;
    // The stress command prints at most this many per-run lines.
    static final int STRESS_LINES_SHOWN = 10;
    // Exit code of run and summary when the tally fails.
    static final int EXIT_FAILURE = 1;

    // generate: fixed seed so the sample data and EXPECTED.txt are the same every time.
    static final long GENERATE_SEED = 42;
    static final int GENERATE_MIN_KG = 16_000;
    static final int GENERATE_KG_RANGE = 10_600;

    // Folder holding the manifest files this tally reads.
    final Path dataDir;
    // Limit for reading every file of one run. Tests can set a shorter one.
    final Duration timeout;

    // The fields below are written only by the calling thread, after the pool has finished.
    // Kilograms loaded per vessel.
    Map<String, Long> vesselTotals = Map.of();
    // Containers over their legal limit.
    long overweightContainers = 0;
    // One flag per overweight container, in file order.
    List<String> warnings = List.of();
    // Overweight containers per vessel.
    Map<String, Long> overweightByVessel = Map.of();

    // Counts every log reader opened and closed. The stress mode reports them.
    static final AtomicInteger READERS_OPENED = new AtomicInteger();
    static final AtomicInteger READERS_CLOSED = new AtomicInteger();

    BatchTally() {
        this(DATA);
    }

    BatchTally(Path dataDir) {
        this(dataDir, Duration.ofSeconds(TIMEOUT_SECONDS));
    }

    BatchTally(Path dataDir, Duration timeout) {
        this.dataDir = dataDir;
        this.timeout = timeout;
    }

    public static void main(String[] args) throws Exception {
        String cmd = args.length > 0 ? args[0] : "run";
        switch (cmd) {
            case "generate" -> generate();
            case "summary" -> reportFailure(() -> new BatchTally().summaryOnce());
            case "stress" -> stress(intArg(args, 1, DEFAULT_STRESS_RUNS),
                    intArg(args, 2, DEFAULT_STRESS_THREADS));
            default -> reportFailure(() -> new BatchTally().runOnce());
        }
    }

    // A command that may end with a ManifestException.
    interface Command {
        void run() throws Exception;
    }

    // A failed run prints a short error with its causes instead of a stack trace, then exits.
    // Only ManifestException is handled here; anything else is a bug and keeps its stack trace.
    static void reportFailure(Command command) throws Exception {
        try {
            command.run();
        } catch (ManifestException e) {
            errorLines(e).forEach(System.err::println);
            System.exit(EXIT_FAILURE);
        }
    }

    // "error: <message>", then one "  caused by: <class>: <message>" line per cause in the chain.
    static List<String> errorLines(ManifestException e) {
        List<String> lines = new ArrayList<>();
        lines.add("error: " + e.getMessage());
        for (Throwable c = e.getCause(); c != null; c = c.getCause()) {
            lines.add("  caused by: " + c.getClass().getName() + ": " + c.getMessage());
        }
        return lines;
    }

    static int intArg(String[] args, int index, int fallback) {
        return args.length > index ? Integer.parseInt(args[index]) : fallback;
    }

    // Read one log file. Its figures are kept locally and returned.
    // Any problem with the file ends the read with a ManifestException naming the file.
    FileResult readFile(Path f) {
        // try-with-resources closes the reader on success and on every exception path.
        try (BufferedReader reader = openLog(f)) {
            return readLines(f, reader);
        } catch (IOException e) {
            throw new ManifestException(f, "could not read the file", e);
        }
    }

    static FileResult readLines(Path f, BufferedReader reader) throws IOException {
        Map<String, Long> totals = new HashMap<>();
        long overweight = 0;
        List<String> flags = new ArrayList<>();
        Map<String, Long> overweightByVessel = new HashMap<>();
        int lineNumber = 0;
        String text;
        while ((text = reader.readLine()) != null) {
            Consignment line = parseLine(f, ++lineNumber, text);
            totals.merge(line.vessel(), line.kg(), Long::sum);
            if (line.kg() > limitKg(line)) {
                overweight++;
                flags.add(flagText(line));
                overweightByVessel.merge(line.vessel(), 1L, Long::sum);
            }
        }
        return new FileResult(totals, overweight, flags, overweightByVessel);
    }

    // Strict parse: exactly four fields, a numeric weight and a known consignment type.
    static Consignment parseLine(Path file, int lineNumber, String line) {
        String[] p = line.split(",", -1);
        if (p.length != FIELD_COUNT) {
            throw new ManifestException(file, lineNumber, "expected " + FIELD_COUNT
                    + " fields but found " + p.length + ": " + line, null);
        }
        long kg = parseWeight(file, lineNumber, p[3]);
        // The type is free text, so this switch needs a default: it rejects any unknown type.
        return switch (p[2]) {
            case "DOMESTIC" -> new Domestic(p[0], p[1], kg);
            case "EXPORT" -> new Export(p[0], p[1], kg);
            default -> throw new ManifestException(file, lineNumber,
                    "unknown consignment type: " + p[2], null);
        };
    }

    static long parseWeight(Path file, int lineNumber, String text) {
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException e) {
            throw new ManifestException(file, lineNumber, "weight is not a number: " + text, e);
        }
    }

    // No default: Consignment is sealed, so a new type fails to compile here until it is handled.
    static long limitKg(Consignment c) {
        return switch (c) {
            case Domestic d -> DOMESTIC_LIMIT_KG;
            case Export e -> EXPORT_LIMIT_KG;
        };
    }

    // No default, for the same reason as limitKg.
    static String limitLabel(Consignment c) {
        return switch (c) {
            case Domestic d -> "domestic limit " + DOMESTIC_LIMIT_KG;
            case Export e -> "export limit " + EXPORT_LIMIT_KG;
        };
    }

    // No default, for the same reason as limitKg. The text written to a manifest file.
    static String typeName(Consignment c) {
        return switch (c) {
            case Domestic d -> "DOMESTIC";
            case Export e -> "EXPORT";
        };
    }

    static String flagText(Consignment line) {
        return "Overweight: " + line.id() + " on " + line.vessel() + ", " + line.kg()
                + " kg (" + limitLabel(line) + ")";
    }

    long tally(int threads) throws Exception {
        List<FileResult> results = readAll(listData(), threads);
        vesselTotals = mergeTotals(results);
        overweightByVessel = mergeCounts(results, FileResult::overweightByVessel);
        overweightContainers = sumOverweight(results);
        warnings = mergeWarnings(results);
        long grand = 0;
        for (long v : vesselTotals.values()) {
            grand += v;
        }
        return grand;
    }

    // Reads every file on the pool and returns the results in file order.
    // One deadline, set here, covers the whole run rather than each file in turn.
    List<FileResult> readAll(List<Path> files, int threads) {
        long deadline = System.nanoTime() + timeout.toNanos();
        // close() shuts the pool down and waits for running tasks, so no worker outlives this.
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Future<FileResult>> futures = new ArrayList<>();
            for (Path f : files) {
                futures.add(pool.submit(() -> readFile(f)));
            }
            try {
                return collect(files, futures, deadline);
            } catch (RuntimeException e) {
                // A timeout or failed file ends the run. Cancel queued files so close() does
                // not wait for them, then pass the failure on. No partial totals are kept.
                pool.shutdownNow();
                throw e;
            }
        }
    }

    // Collects the results in file order. The first failed file ends the run with its cause.
    List<FileResult> collect(List<Path> files, List<Future<FileResult>> futures, long deadline) {
        List<FileResult> results = new ArrayList<>();
        for (int i = 0; i < futures.size(); i++) {
            results.add(await(files.get(i), futures.get(i), deadline));
        }
        return results;
    }

    // Waits only for the time left before the deadline. Once it has passed, the wait is zero,
    // so a result that is not ready yet ends the run at once with a TimeoutException.
    FileResult await(Path file, Future<FileResult> future, long deadline) {
        try {
            long left = Math.max(0L, deadline - System.nanoTime());
            return future.get(left, TimeUnit.NANOSECONDS);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof ManifestException m) {
                throw m;
            }
            throw new ManifestException(file, "worker failed", e.getCause());
        } catch (TimeoutException e) {
            throw new ManifestException(file, "not read within the " + limitText()
                    + " limit for the run", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ManifestException(file, "interrupted while waiting for the result", e);
        }
    }

    // The run limit as text: whole seconds as "60 s", anything else in milliseconds.
    String limitText() {
        if (timeout.toMillis() % MILLIS_PER_SECOND == 0) {
            return timeout.toSeconds() + " s";
        }
        return timeout.toMillis() + " ms";
    }

    // Runs on the calling thread only, so a plain HashMap is safe here.
    static Map<String, Long> mergeTotals(Iterable<FileResult> results) {
        return mergeCounts(results, FileResult::totals);
    }

    // Adds up one per-vessel map from every file. Runs on the calling thread only.
    static Map<String, Long> mergeCounts(Iterable<FileResult> results,
            Function<FileResult, Map<String, Long>> part) {
        Map<String, Long> merged = new HashMap<>();
        for (FileResult result : results) {
            part.apply(result).forEach((vessel, n) -> merged.merge(vessel, n, Long::sum));
        }
        return merged;
    }

    // Runs on the calling thread only, after the pool has finished.
    static long sumOverweight(Iterable<FileResult> results) {
        long sum = 0;
        for (FileResult result : results) {
            sum += result.overweight();
        }
        return sum;
    }

    // Runs on the calling thread only, after the pool has finished. Keeps file order.
    static List<String> mergeWarnings(Iterable<FileResult> results) {
        List<String> merged = new ArrayList<>();
        for (FileResult result : results) {
            merged.addAll(result.warnings());
        }
        return List.copyOf(merged);
    }

    void runOnce() throws Exception {
        long grand = tally(RUN_THREADS);
        System.out.println(vesselTotals.size() + " vessels loaded, " + grand + " kg in total.");
        System.out.println(overweightContainers
                + " containers over their legal limit, for example:");
        warnings.stream().limit(EXAMPLE_FLAGS).forEach(w -> System.out.println("  " + w));
    }

    void summaryOnce() throws Exception {
        tally(RUN_THREADS);
        System.out.println("Vessels with most overweight containers:");
        topOverweight(overweightByVessel, SUMMARY_LIMIT)
                .forEach(e -> System.out.println("  " + e.getKey() + ": " + e.getValue()));
    }

    // Sorted by count descending, then by vessel name, limited to the given number of vessels.
    static List<Map.Entry<String, Long>> topOverweight(Map<String, Long> counts, int limit) {
        return counts.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed()
                        .thenComparing(Map.Entry.comparingByKey()))
                .limit(limit)
                .toList();
    }

    static BufferedReader openLog(Path f) throws IOException {
        FileReader file = new FileReader(f.toFile());
        // Counted only once the file is open, so a file that cannot be opened (for example a
        // directory) is not counted as an opened reader that was never closed.
        READERS_OPENED.incrementAndGet();
        return new BufferedReader(file) {
            @Override public void close() throws IOException {
                READERS_CLOSED.incrementAndGet();
                super.close();
            }
        };
    }

    List<Path> listData() throws IOException {
        List<Path> out = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dataDir, "*.log")) {
            for (Path p : ds) {
                out.add(p);
            }
        }
        out.sort(Comparator.naturalOrder());
        return out;
    }

    // ---------------------------------------------------------------- generate
    static void generate() throws IOException {
        clearData();
        Random rnd = new Random(GENERATE_SEED);
        long expectedGrand = 0;
        long expectedOverweight = 0;
        Set<String> expectedWarnings = new HashSet<>();
        for (int i = 0; i < FILES; i++) {
            List<Consignment> records = randomRecords(rnd, i + 1);
            for (Consignment c : records) {
                expectedGrand += c.kg();
                if (c.kg() > limitKg(c)) {
                    expectedOverweight++;
                    expectedWarnings.add(flagText(c));
                }
            }
            writeManifest(records);
        }
        writeExpected(expectedGrand, expectedOverweight, expectedWarnings.size());
    }

    static void clearData() throws IOException {
        Files.createDirectories(DATA);
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(DATA, "*.log")) {
            for (Path p : ds) {
                Files.delete(p);
            }
        }
    }

    // The random calls are made in the same order as before, so the data stays the same.
    static List<Consignment> randomRecords(Random rnd, int fileNumber) {
        String vessel = String.format("VESSEL_%03d", fileNumber);
        List<Consignment> records = new ArrayList<>();
        for (int j = 0; j < RECORDS_PER_FILE; j++) {
            String container = String.format("DUA%03d-%02d", fileNumber, j + 1);
            boolean export = rnd.nextBoolean();
            long kg = GENERATE_MIN_KG + rnd.nextInt(GENERATE_KG_RANGE);
            records.add(export ? new Export(vessel, container, kg)
                    : new Domestic(vessel, container, kg));
        }
        return records;
    }

    static void writeManifest(List<Consignment> records) throws IOException {
        StringBuilder sb = new StringBuilder();
        for (Consignment c : records) {
            sb.append(c.vessel()).append(',').append(c.id()).append(',')
                    .append(typeName(c)).append(',').append(c.kg()).append('\n');
        }
        String vessel = records.get(0).vessel();
        Files.writeString(DATA.resolve(vessel + "_manifest.log"), sb.toString());
    }

    static void writeExpected(long grand, long overweight, int flags) throws IOException {
        String line = grand + "," + overweight + "," + flags + "\n";
        Files.writeString(DATA.resolve(EXPECTED_FILE), line);
        System.out.println("Generated " + FILES + " files. Expected: grand total " + grand
                + ", overweight containers " + overweight + ", " + flags + " overweight flags.");
    }

    // ---------------------------------------------------------------- stress
    // Tallies the results of a stress session. Used by the calling thread only.
    static final class StressCounts {
        int wrong;
        int crashedRuns;
        int shown;

        boolean showNext() {
            return shown++ < STRESS_LINES_SHOWN;
        }
    }

    static void stress(int runs, int threads) throws Exception {
        long[] expected = readExpected();
        READERS_OPENED.set(0);
        READERS_CLOSED.set(0);
        StressCounts counts = new StressCounts();
        for (int i = 0; i < runs; i++) {
            stressRun(i, threads, expected, counts);
        }
        System.out.println("--- " + runs + " runs on " + threads + " threads: " + counts.wrong
                + " wrong, " + counts.crashedRuns + " with a crashed worker, "
                + (runs - counts.wrong) + " correct");
        System.out.println("--- log readers opened: " + READERS_OPENED.get()
                + ", closed: " + READERS_CLOSED.get());
    }

    // EXPECTED.txt holds: grand total, overweight containers, overweight flags.
    static long[] readExpected() throws IOException {
        String[] e = Files.readString(DATA.resolve(EXPECTED_FILE)).trim().split(",");
        return new long[] {Long.parseLong(e[0]), Long.parseLong(e[1]), Long.parseLong(e[2])};
    }

    static void stressRun(int run, int threads, long[] expected, StressCounts counts)
            throws Exception {
        BatchTally job = new BatchTally();
        long grand;
        try {
            grand = job.tally(threads);
        } catch (ManifestException ex) {
            // Stress measures failures rather than stopping at the first one. With submit() a
            // worker failure reaches the caller here, so the run is counted as wrong and with
            // a crashed worker, and it appears in the summary line.
            counts.wrong++;
            counts.crashedRuns++;
            if (counts.showNext()) {
                System.out.println("run " + run + ": failed, a worker thread crashed: " + ex);
            }
            return;
        }
        recordRun(run, grand, job, expected, counts);
    }

    // A run that finished is either correct or wrong. Failed runs are counted in stressRun.
    static void recordRun(int run, long grand, BatchTally job, long[] expected,
            StressCounts counts) {
        boolean bad = grand != expected[0] || job.overweightContainers != expected[1]
                || job.warnings.size() != expected[2];
        if (!bad) {
            return;
        }
        counts.wrong++;
        if (counts.showNext()) {
            System.out.println("run " + run + ": grand " + grand + " (expected " + expected[0]
                    + "), overweight containers " + job.overweightContainers + " (expected "
                    + expected[1] + "), overweight flags " + job.warnings.size() + " (expected "
                    + expected[2] + ")");
        }
    }
}
