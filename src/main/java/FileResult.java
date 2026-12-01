import java.util.Map;

// The tally for one manifest file. Immutable, so it can be handed from a worker thread to the
// caller without any further synchronisation.
public record FileResult(Map<String, Long> totals, long overweight) {

    public FileResult {
        totals = Map.copyOf(totals);
    }
}
