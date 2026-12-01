import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

// Dua Timber Exporters: daily manifest tally.
// Reads the port's manifest files, one per vessel, totals the weight loaded on each
// vessel, and flags every container over its legal limit before the ship sails.
// Domestic and export consignments have different limits. It works in a quiet week.
// Run "stress" to see the trouble the clerks keep hitting.
public class BatchTally {

    static final int FILES = 150;
    static final int RECORDS_PER_FILE = 60;
    static final Path DATA = Paths.get("data");

    // Kilograms loaded per vessel. Written only by the calling thread, after the pool has finished.
    Map<String, Long> vesselTotals = Map.of();
    // Containers over their legal limit. Written only by the calling thread, after the pool has finished.
    long overweightContainers = 0;
    // One flag per overweight container. Written only by the calling thread, after the pool has finished.
    List<String> warnings = List.of();

    // Counts every log reader opened and closed. The stress mode reports them.
    static final AtomicInteger READERS_OPENED = new AtomicInteger();
    static final AtomicInteger READERS_CLOSED = new AtomicInteger();

    public static void main(String[] args) throws Exception {
        String cmd = args.length > 0 ? args[0] : "run";
        switch (cmd) {
            case "generate" -> generate();
            case "stress" -> stress(args.length > 1 ? Integer.parseInt(args[1]) : 200,
                                    args.length > 2 ? Integer.parseInt(args[2]) : 16);
            default -> new BatchTally().runOnce();
        }
    }

    // Read one log file. Its vessel totals, overweight count and flags are kept locally and returned.
    FileResult readFile(Path f) {
        Map<String, Long> totals = new HashMap<>();
        long overweight = 0;
        List<String> flags = new ArrayList<>();
        // try-with-resources closes the reader on success and on every exception path.
        try (BufferedReader reader = openLog(f)) {
            String line;
            while ((line = reader.readLine()) != null) {
                String[] p = line.split(",");
                String key = p[0];
                String id = p[1];
                String type = p[2];
                long value = Long.parseLong(p[3]);
                if (type.equals("DOMESTIC")) {
                    totals.merge(key, value, Long::sum);
                    if (value > 28000) {
                        overweight++;
                        flags.add("Overweight: " + id + " on " + key + ", " + value + " kg (domestic limit 28000)");
                    }
                } else if (type.equals("EXPORT")) {
                    totals.merge(key, value, Long::sum);
                    if (value > 26000) {
                        overweight++;
                        flags.add("Overweight: " + id + " on " + key + ", " + value + " kg (export limit 26000)");
                    }
                }
            }
        } catch (IOException e) {
            System.out.println("could not read " + f + ": " + e.getMessage());
        }
        return new FileResult(totals, overweight, flags);
    }

    long tally(int threads) throws Exception {
        // The queue is the only object the workers write to: one add per file.
        Queue<FileResult> results = new ConcurrentLinkedQueue<>();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        for (Path f : listData()) pool.execute(() -> results.add(readFile(f)));
        pool.shutdown();
        pool.awaitTermination(1, TimeUnit.MINUTES);
        vesselTotals = mergeTotals(results);
        overweightContainers = sumOverweight(results);
        warnings = mergeWarnings(results);
        long grand = 0;
        for (long v : vesselTotals.values()) grand += v;
        return grand;
    }

    // Runs on the calling thread only, so a plain HashMap is safe here.
    static Map<String, Long> mergeTotals(Iterable<FileResult> results) {
        Map<String, Long> merged = new HashMap<>();
        for (FileResult result : results) {
            result.totals().forEach((vessel, kg) -> merged.merge(vessel, kg, Long::sum));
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

    static BufferedReader openLog(Path f) throws IOException {
        READERS_OPENED.incrementAndGet();
        return new BufferedReader(new FileReader(f.toFile())) {
            @Override public void close() throws IOException {
                READERS_CLOSED.incrementAndGet();
                super.close();
            }
        };
    }

    static List<Path> listData() throws IOException {
        List<Path> out = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(DATA, "*.log")) {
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
            long grand = job.tally(threads);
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
