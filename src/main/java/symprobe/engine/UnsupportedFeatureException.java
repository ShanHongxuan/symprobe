package symprobe.engine;

/**
 * Signals that a path uses something the engine does not model. The path is abandoned and counted;
 * its effects are never guessed.
 */
final class UnsupportedFeatureException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    UnsupportedFeatureException(String feature) {
        super(feature, null, false, false);
    }
}
