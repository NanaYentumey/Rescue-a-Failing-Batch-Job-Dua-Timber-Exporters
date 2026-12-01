// One container line from a manifest. The permitted types are closed, so every switch over a
// Consignment must handle each of them, and the compiler reports any switch that does not.
public sealed interface Consignment permits Domestic, Export {

    String vessel();

    String id();

    long kg();
}
