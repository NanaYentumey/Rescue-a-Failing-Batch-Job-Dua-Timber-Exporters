import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

// Dua Timber Exporters: daily manifest tally.
// Reads the port's manifest files, one per vessel, totals the weight loaded on each
// vessel, and flags every container over its legal limit before the ship sails.
// Domestic and export consignments have different limits. It works in a quiet week.
// Run "stress" to see the trouble the clerks keep hitting.
public class BatchTally {

    static final int FILES = 150;
    static final int RECORDS_PER_FILE = 60;
    static final Path DATA = Paths.get("data");

    // Folder holding the manifest files this tally reads.
    final Path dataDir;

    BatchTally() {
        this(DATA);
    }

    BatchTally(Path dataDir) {
        this.dataDir = dataDir;
    }

    // Kilograms loaded per vessel. Written only by the calling thread, after the pool has finished.
    Map<String, Long> vesselTotals = Map.of();
    // Containers over their legal limit. Written only by the calling thread, after the pool has finished.
    long overweightContainers = 0;
    // One flag per overweight container. Written only by the calling thread, after the pool has finished.
    List<String> warnings = List.of();
    // Overweight containers per vessel. Written only by the calling thread, after the pool has finished.
    Map<String, Long> overweightByVessel = Map.of();

    // Counts every log reader opened and closed. The stress mode reports them.
    static final AtomicInteger READERS_OPENED = new AtomicInteger();
    static final AtomicInteger READERS_CLOSED = new AtomicInteger();

    public static void main(String[] args) throws Exception {
        String cmd = args.length > 0 ? args[0] : "run";
        switch (cmd) {
            case "generate" -> generate();
            case "summary" -> new BatchTally().summaryOnce();
            case "stress" -> stress(args.length > 1 ? Integer.parseInt(args[1]) : 200,
                                    args.length > 2 ? Integer.parseInt(args[2]) : 16);
            default -> new BatchTally().runOnce();
        }
    }

    static final int FIELD_COUNT = 4;
    static final long TIMEOUT_SECONDS = 60;
    static final long DOMESTIC_LIMIT_KG = 28_000L;
    static final long EXPORT_LIMIT_KG = 26_000L;
    static final int SUMMARY_LIMIT = 5;

    // Read one log file. Its vessel totals, overweight count and flags are kept locally and returned.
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
        long kg;
        try {
            kg = Long.parseLong(p[3]);
        } catch (NumberFormatException e) {
            throw new ManifestException(file, lineNumber, "weight is not a number: " + p[3], e);
        }
        // The type is free text, so this switch needs a default: it rejects any unknown type.
        return switch (p[2]) {
            case "DOMESTIC" -> new Domestic(p[0], p[1], kg);
            case "EXPORT" -> new Export(p[0], p[1], kg);
            default -> throw new ManifestException(file, lineNumber,
                    "unknown consignment type: " + p[2], null);
        };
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

    static String flagText(Consignment line) {
        return "Overweight: " + line.id() + " on " + line.vessel() + ", " + line.kg()
                + " kg (" + limitLabel(line) + ")";
    }

    long tally(int threads) throws Exception {
        List<Path> files = listData();
        List<FileResult> results;
        // close() shuts the pool down and waits for running tasks, so no worker outlives tally.
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Future<FileResult>> futures = new ArrayList<>();
            for (Path f : files) {
                futures.add(pool.submit(() -> readFile(f)));
            }
            try {
                results = collect(files, futures);
            } catch (RuntimeException e) {
                // A timeout or failed file ends the run. Cancel queued files so close() does not
                // wait for them, then pass the failure on. No partial totals are kept.
                pool.shutdownNow();
                throw e;
            }
        }
        vesselTotals = mergeTotals(results);
        overweightByVessel = mergeCounts(results, FileResult::overweightByVessel);
        overweightContainers = sumOverweight(results);
        warnings = mergeWarnings(results);
        long grand = 0;
        for (long v : vesselTotals.values()) grand += v;
        return grand;
    }

    // Collects the results in file order. The first failed file ends the run with its cause.
    static List<FileResult> collect(List<Path> files, List<Future<FileResult>> futures) {
        List<FileResult> results = new ArrayList<>();
        for (int i = 0; i < futures.size(); i++) {
            results.add(await(files.get(i), futures.get(i)));
        }
        return results;
    }

    static FileResult await(Path file, Future<FileResult> future) {
        try {
            return future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof ManifestException m) {
                throw m;
            }
            throw new ManifestException(file, "worker failed", e.getCause());
        } catch (TimeoutException e) {
            throw new ManifestException(file, "not read within " + TIMEOUT_SECONDS + " s", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ManifestException(file, "interrupted while waiting for the result", e);
        }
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

    // Runs on the calling thread only, after the pool has finished. Follows queue order for now.
    static List<String> mergeWarnings(Iterable<FileResult> results) {
        List<String> merged = new ArrayList<>();
        for (FileResult result : results) {
            merged.addAll(result.warnings());
        }
        return List.copyOf(merged);
    }

    void runOnce() throws Exception {
        long grand = tally(8);
        System.out.println(vesselTotals.size() + " vessels loaded, " + grand + " kg in total.");
        System.out.println(overweightContainers + " containers over their legal limit, for example:");
        warnings.stream().limit(5).forEach(w -> System.out.println("  " + w));
    }

    void summaryOnce() throws Exception {
        tally(8);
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
        READERS_OPENED.incrementAndGet();
        return new BufferedReader(new FileReader(f.toFile())) {
            @Override public void close() throws IOException {
                READERS_CLOSED.incrementAndGet();
                super.close();
            }
        };
    }

    List<Path> listData() throws IOException {
        List<Path> out = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dataDir, "*.log")) {
            for (Path p : ds) out.add(p);
        }
        out.sort(Comparator.naturalOrder());
        return out;
    }

    // ---------------------------------------------------------------- generate
    static void generate() throws IOException {
        Files.createDirectories(DATA);
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(DATA, "*.log")) {
            for (Path p : ds) Files.delete(p);
        }
        Random rnd = new Random(42);
        long expectedGrand = 0, expectedScalar = 0;
        Set<String> expectedWarnings = new HashSet<>();
        for (int i = 0; i < FILES; i++) {
            StringBuilder sb = new StringBuilder();
            String vessel = String.format("VESSEL_%03d", i + 1);
            for (int j = 0; j < RECORDS_PER_FILE; j++) {
                String container = String.format("DUA%03d-%02d", i + 1, j + 1);
                boolean export = rnd.nextBoolean();
                long kg = 16000 + rnd.nextInt(10600);
                long limit = export ? 26000 : 28000;
                sb.append(vessel).append(',').append(container).append(export ? ",EXPORT," : ",DOMESTIC,").append(kg).append('\n');
                expectedGrand += kg;
                if (kg > limit) {
                    expectedScalar++;
                    expectedWarnings.add("Overweight: " + container + " on " + vessel + ", " + kg + " kg ("
                            + (export ? "export limit 26000" : "domestic limit 28000") + ")");
                }
            }
            Files.writeString(DATA.resolve(vessel + "_manifest.log"), sb.toString());
        }
        Files.writeString(DATA.resolve("EXPECTED.txt"),
                expectedGrand + "," + expectedScalar + "," + expectedWarnings.size() + "\n");
        System.out.println("Generated " + FILES + " files. Expected: grand total " + expectedGrand
                + ", overweight containers " + expectedScalar + ", " + expectedWarnings.size() + " overweight flags.");
    }

    // ---------------------------------------------------------------- stress
    static void stress(int runs, int threads) throws Exception {
        String[] e = Files.readString(DATA.resolve("EXPECTED.txt")).trim().split(",");
        long expGrand = Long.parseLong(e[0]), expScalar = Long.parseLong(e[1]);
        int expWarnings = Integer.parseInt(e[2]);
        AtomicInteger crashedWorkers = new AtomicInteger();
        Thread.setDefaultUncaughtExceptionHandler((t, ex) -> crashedWorkers.incrementAndGet());
        READERS_OPENED.set(0);
        READERS_CLOSED.set(0);
        int wrong = 0, crashedRuns = 0, shown = 0;
        for (int i = 0; i < runs; i++) {
            int before = crashedWorkers.get();
            BatchTally job = new BatchTally();
            long grand;
            try {
                grand = job.tally(threads);
            } catch (ManifestException ex) {
                // With submit() a worker failure reaches the caller here, not the uncaught
                // handler. The run is counted as wrong and with a crashed worker.
                wrong++;
                crashedRuns++;
                if (shown++ < 10) {
                    System.out.println("run " + i + ": failed, a worker thread crashed: " + ex);
                }
                continue;
            }
            boolean crashed = crashedWorkers.get() > before;
            boolean bad = grand != expGrand || job.overweightContainers != expScalar || job.warnings.size() != expWarnings;
            if (crashed) crashedRuns++;
            if (bad) wrong++;
            if ((crashed || bad) && shown++ < 10) {
                System.out.println("run " + i + ": grand " + grand + " (expected " + expGrand + "), overweight containers "
                        + job.overweightContainers + " (expected " + expScalar + "), overweight flags " + job.warnings.size()
                        + " (expected " + expWarnings + ")" + (crashed ? ", a worker thread crashed" : ""));
            }
        }
        System.out.println("--- " + runs + " runs on " + threads + " threads: " + wrong + " wrong, "
                + crashedRuns + " with a crashed worker, " + (runs - wrong) + " correct");
        System.out.println("--- log readers opened: " + READERS_OPENED.get() + ", closed: " + READERS_CLOSED.get());
    }
}
