import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

// Writes the sample manifests into data/ and the expected answer into data/EXPECTED.txt.
// Used by the generate command only; the tally itself never calls it.
final class DataGenerator {

    static final int FILES = 150;
    static final int RECORDS_PER_FILE = 60;
    // Holds: grand total, overweight containers, overweight flags.
    static final String EXPECTED_FILE = "EXPECTED.txt";

    // Fixed seed so the sample data and EXPECTED.txt are the same every time.
    static final long GENERATE_SEED = 42;
    static final int GENERATE_MIN_KG = 16_000;
    static final int GENERATE_KG_RANGE = 10_600;

    private DataGenerator() {
    }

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
                if (c.kg() > BatchTally.limitKg(c)) {
                    expectedOverweight++;
                    expectedWarnings.add(BatchTally.flagText(c));
                }
            }
            writeManifest(records);
        }
        writeExpected(expectedGrand, expectedOverweight, expectedWarnings.size());
    }

    static void clearData() throws IOException {
        Files.createDirectories(BatchTally.DATA);
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(BatchTally.DATA, "*.log")) {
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

    // No default: Consignment is sealed, so a new type fails to compile here until it is handled.
    // The text written to a manifest file.
    static String typeName(Consignment c) {
        return switch (c) {
            case Domestic ignored -> "DOMESTIC";
            case Export ignored -> "EXPORT";
        };
    }

    static void writeManifest(List<Consignment> records) throws IOException {
        StringBuilder sb = new StringBuilder();
        for (Consignment c : records) {
            sb.append(c.vessel()).append(',').append(c.id()).append(',')
                    .append(typeName(c)).append(',').append(c.kg()).append('\n');
        }
        String vessel = records.get(0).vessel();
        Files.writeString(BatchTally.DATA.resolve(vessel + "_manifest.log"), sb.toString());
    }

    static void writeExpected(long grand, long overweight, int flags) throws IOException {
        String line = grand + "," + overweight + "," + flags + "\n";
        Files.writeString(BatchTally.DATA.resolve(EXPECTED_FILE), line);
        System.out.println("Generated " + FILES + " files. Expected: grand total " + grand
                + ", overweight containers " + overweight + ", " + flags + " overweight flags.");
    }
}
