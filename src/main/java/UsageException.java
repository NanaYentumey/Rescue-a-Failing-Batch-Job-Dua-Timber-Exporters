import java.io.Serial;

// A command-line argument is not valid. The message names the bad value; main prints it with
// the usage line instead of a stack trace.
public class UsageException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    public UsageException(String message) {
        super(message);
    }
}
