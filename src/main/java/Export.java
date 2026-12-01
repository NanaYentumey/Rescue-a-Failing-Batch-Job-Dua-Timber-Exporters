// An export consignment. Its legal limit is set in BatchTally.limitKg.
public record Export(String vessel, String id, long kg) implements Consignment { }
