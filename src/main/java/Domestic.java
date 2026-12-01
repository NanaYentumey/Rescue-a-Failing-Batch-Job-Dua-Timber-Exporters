// A domestic consignment. Its legal limit is set in BatchTally.limitKg.
public record Domestic(String vessel, String id, long kg) implements Consignment { }
