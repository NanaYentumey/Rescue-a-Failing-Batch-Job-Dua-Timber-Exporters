import java.io.Serial;
import java.nio.file.Path;

// A manifest file could not be tallied. The message names the file (and the line when known),
// and the original exception is kept as the cause.
public class ManifestException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    public ManifestException(Path file, String message, Throwable cause) {
        super(file + ": " + message, cause);
    }

    public ManifestException(Path file, int lineNumber, String message, Throwable cause) {
        super(file + " line " + lineNumber + ": " + message, cause);
    }
}
