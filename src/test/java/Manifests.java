import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

// Test helpers: write small manifest files and read the expected figures for the sample data.
final class Manifests {

    static final Path SAMPLE_DATA = Path.of("data");
    static final int SAMPLE_FILES = 150;

    private Manifests() {
    }

    static Path write(Path dir, String name, String... lines) throws IOException {
        return Files.write(dir.resolve(name), List.of(lines));
    }

    static String line(String vessel, String id, String type, long kg) {
        return vessel + "," + id + "," + type + "," + kg;
    }

    // EXPECTED.txt holds: grand total, overweight containers, overweight flags.
    static long[] expected() throws IOException {
        String[] parts = Files.readString(SAMPLE_DATA.resolve("EXPECTED.txt")).trim().split(",");
        return new long[] {Long.parseLong(parts[0]), Long.parseLong(parts[1]),
                Long.parseLong(parts[2])};
    }
}
