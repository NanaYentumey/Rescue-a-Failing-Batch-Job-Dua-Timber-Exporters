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
import java.util.List;
import java.util.Map;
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

    // Default folder for the manifests, also used by DataGenerator and StressRunner.
    static final Path DATA = Paths.get("data");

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
    // Exit code of a command that finished normally.
    static final int EXIT_OK = 0;
    // Exit code of run and summary when the tally fails.
    static final int EXIT_FAILURE = 1;
    // Exit code when the command-line arguments are not valid.
    static final int EXIT_USAGE = 2;
    static final String STRESS_USAGE =
            "usage: stress [runs] [threads]  (both whole numbers of at least 1)";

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

    // The only place that exits the JVM, and only for a non-zero code, so a successful
    // command ends normally.
    public static void main(String[] args) throws IOException {
        int code = dispatch(args);
        if (code != EXIT_OK) {
            System.exit(code);
        }
    }

    // Runs the command named by the first argument and returns its exit code.
    static int dispatch(String[] args) throws IOException {
        String cmd = args.length > 0 ? args[0] : "run";
        return switch (cmd) {
            case "generate" -> {
                DataGenerator.generate();
                yield EXIT_OK;
            }
            case "summary" -> reportFailure(() -> new BatchTally().summaryOnce());
            case "stress" -> stressCommand(args);
            default -> reportFailure(() -> new BatchTally().runOnce());
        };
    }

    // Bad arguments print the usage line and the bad value to stderr, without a stack trace.
    static int stressCommand(String[] args) throws IOException {
        int runs;
        int threads;
        try {
            runs = countArg(args, 1, StressRunner.DEFAULT_STRESS_RUNS);
            threads = countArg(args, 2, StressRunner.DEFAULT_STRESS_THREADS);
        } catch (UsageException e) {
            System.err.println(STRESS_USAGE);
            System.err.println(e.getMessage());
            return EXIT_USAGE;
        }
        StressRunner.stress(runs, threads);
        return EXIT_OK;
    }

    // A command that may end with a ManifestException.
    interface Command {
        void run() throws IOException;
    }

    // A failed run prints a short error with its causes instead of a stack trace and returns
    // EXIT_FAILURE. Only ManifestException is handled here; anything else is a bug and keeps
    // its stack trace.
    static int reportFailure(Command command) throws IOException {
        try {
            command.run();
            return EXIT_OK;
        } catch (ManifestException e) {
            errorLines(e).forEach(System.err::println);
            return EXIT_FAILURE;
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

    // The argument at index as a whole number of at least 1, or the fallback when it is absent.
    static int countArg(String[] args, int index, int fallback) {
        if (args.length <= index) {
            return fallback;
        }
        int value;
        try {
            value = Integer.parseInt(args[index]);
        } catch (NumberFormatException e) {
            throw new UsageException("not a whole number: " + args[index]);
        }
        if (value < 1) {
            throw new UsageException("must be at least 1: " + args[index]);
        }
        return value;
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
            case Domestic ignored -> DOMESTIC_LIMIT_KG;
            case Export ignored -> EXPORT_LIMIT_KG;
        };
    }

    // No default, for the same reason as limitKg.
    static String limitLabel(Consignment c) {
        return switch (c) {
            case Domestic ignored -> "domestic limit " + DOMESTIC_LIMIT_KG;
            case Export ignored -> "export limit " + EXPORT_LIMIT_KG;
        };
    }

    static String flagText(Consignment line) {
        return "Overweight: " + line.id() + " on " + line.vessel() + ", " + line.kg()
                + " kg (" + limitLabel(line) + ")";
    }

    long tally(int threads) throws IOException {
        if (threads < 1) {
            throw new IllegalArgumentException("threads must be at least 1, was " + threads);
        }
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
                // Residual risk: shutdownNow() only interrupts running tasks. A task that
                // ignores the interrupt (for example a read blocked in the operating system)
                // keeps running, and close() waits for it. See DIAGNOSIS.md 1.9 "Known limit".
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
            throw new ManifestException(file, "worker failed with "
                    + e.getCause().getClass().getName(), e.getCause());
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

    void runOnce() throws IOException {
        long grand = tally(RUN_THREADS);
        System.out.println(vesselTotals.size() + " vessels loaded, " + grand + " kg in total.");
        System.out.println(overweightContainers
                + " containers over their legal limit, for example:");
        warnings.stream().limit(EXAMPLE_FLAGS).forEach(w -> System.out.println("  " + w));
    }

    void summaryOnce() throws IOException {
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
}
