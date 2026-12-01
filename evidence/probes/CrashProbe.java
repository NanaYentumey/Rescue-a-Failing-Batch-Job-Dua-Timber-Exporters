import java.nio.file.Files;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

// Baseline probe for the unmodified starter BatchTally.
// Runs tally(threads) N times, records every uncaught worker exception by class and by its
// top stack frame inside BatchTally or java.util, and prints which figures were wrong.
// Uses only package-private members of the starter. Not expected to compile after the first fix.
// Usage: java -cp "target/classes;target/probes" CrashProbe [runs] [threads]
public class CrashProbe {

    public static void main(String[] args) throws Exception {
        int runs = args.length > 0 ? Integer.parseInt(args[0]) : 200;
        int threads = args.length > 1 ? Integer.parseInt(args[1]) : 16;
        String[] e = Files.readString(BatchTally.DATA.resolve("EXPECTED.txt")).trim().split(",");
        long expGrand = Long.parseLong(e[0]);
        long expScalar = Long.parseLong(e[1]);
        int expWarnings = Integer.parseInt(e[2]);
        int expVessels = BatchTally.listData().size();

        Map<String, LongAdder> exceptionTypes = new ConcurrentHashMap<>();
        AtomicInteger crashes = new AtomicInteger();
        // Same mechanism as the stress mode: a worker that throws ends in this handler.
        // The handler can run just after awaitTermination returns, so a crash may be
        // attributed to the following run, as in the stress mode.
        Thread.setDefaultUncaughtExceptionHandler((t, ex) -> {
            crashes.incrementAndGet();
            exceptionTypes.computeIfAbsent(describe(ex), k -> new LongAdder()).increment();
        });

        Breakdown all = new Breakdown();
        Breakdown noCrash = new Breakdown();
        for (int i = 0; i < runs; i++) {
            int before = crashes.get();
            BatchTally job = new BatchTally();
            long grand = job.tally(threads);
            boolean crashed = crashes.get() > before;
            boolean badGrand = grand != expGrand;
            boolean badScalar = job.overweightContainers != expScalar;
            boolean badWarnings = job.warnings.size() != expWarnings;
            boolean badVessels = job.totals.size() != expVessels;
            all.add(crashed, badGrand, badScalar, badWarnings, badVessels);
            if (!crashed) {
                noCrash.add(false, badGrand, badScalar, badWarnings, badVessels);
            }
        }

        System.out.println("CrashProbe: " + runs + " runs of tally(" + threads + ") on " + expVessels
                + " files; expected grand " + expGrand + ", overweight " + expScalar
                + ", flags " + expWarnings + ", vessels " + expVessels);
        all.print("all runs");
        noCrash.print("runs without a crashed worker");
        System.out.println("uncaught worker exceptions: " + crashes.get());
        Map<String, Long> sorted = new TreeMap<>();
        exceptionTypes.forEach((k, v) -> sorted.put(k, v.sum()));
        sorted.forEach((k, v) -> System.out.println("  " + v + " x " + k));
    }

    // Exception class plus the first stack frame in BatchTally or java.util.
    static String describe(Throwable ex) {
        for (StackTraceElement f : ex.getStackTrace()) {
            String c = f.getClassName();
            if (c.startsWith("BatchTally") || c.startsWith("java.util.")) {
                return ex.getClass().getName() + " at " + c + "." + f.getMethodName()
                        + ":" + f.getLineNumber();
            }
        }
        return ex.getClass().getName() + " (no frame in BatchTally or java.util)";
    }

    static final class Breakdown {
        int runs, crashed, grand, scalar, warnings, vessels, anyWrong;

        void add(boolean c, boolean g, boolean s, boolean w, boolean v) {
            runs++;
            if (c) { crashed++; }
            if (g) { grand++; }
            if (s) { scalar++; }
            if (w) { warnings++; }
            if (v) { vessels++; }
            if (g || s || w || v) { anyWrong++; }
        }

        void print(String label) {
            System.out.println(label + " (" + runs + "): any figure wrong " + anyWrong
                    + ", wrong grand total " + grand + ", wrong overweight count " + scalar
                    + ", wrong flag count " + warnings + ", wrong vessel count " + vessels
                    + ", with a crashed worker " + crashed);
        }
    }
}
