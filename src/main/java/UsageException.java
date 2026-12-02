// A command-line argument is not valid. The message names the bad value; main prints it with
// the usage line instead of a stack trace.
public class UsageException extends RuntimeException {
    public UsageException(String message) {
        super(message);
    }
}
