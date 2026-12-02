import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

// Test helpers: write small manifest files and read the expected figures for the sample data.
final class Manifests {

    static final Path SAMPLE_DATA = Path.of("data");
    static final String LOG_GLOB = "*.log";
    static final String FIELD_SEPARATOR = ",";

    private Manifests() {
    }

    static Path write(Path dir, String name, String... lines) throws IOException {
        return Files.write(dir.resolve(name), List.of(lines));
    }

    static String line(String vessel, String id, String type, long kg) {
        return vessel + FIELD_SEPARATOR + id + FIELD_SEPARATOR + type + FIELD_SEPARATOR + kg;
    }

    // EXPECTED.txt holds: grand total, overweight containers, overweight flags.
    static long[] expected() throws IOException {
        String[] parts = Files.readString(SAMPLE_DATA.resolve("EXPECTED.txt")).trim()
                .split(FIELD_SEPARATOR);
        return new long[] {Long.parseLong(parts[0]), Long.parseLong(parts[1]),
                Long.parseLong(parts[2])};
    }

    // The manifest files in the sample data, in sorted order.
    static List<Path> sampleLogFiles() throws IOException {
        try (DirectoryStream<Path> files = Files.newDirectoryStream(SAMPLE_DATA, LOG_GLOB)) {
            List<Path> list = new ArrayList<>();
            files.forEach(list::add);
            list.sort(null);
            return list;
        }
    }

    // The distinct vessel names (first field of every line) across the sample data.
    static int sampleVesselCount() throws IOException {
        Set<String> vessels = new HashSet<>();
        for (Path file : sampleLogFiles()) {
            try (Stream<String> lines = Files.lines(file)) {
                lines.filter(l -> !l.isBlank())
                        .forEach(l -> vessels.add(l.split(FIELD_SEPARATOR, -1)[0]));
            }
        }
        return vessels.size();
    }
}
