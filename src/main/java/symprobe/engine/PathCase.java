package symprobe.engine;

import java.util.List;

/**
 * A concrete test case for one explored path.
 *
 * @param arguments boxed primitives, primitive arrays or null, one per parameter
 * @param prediction what the engine expects to happen for these arguments
 */
public record PathCase(List<Object> arguments, Prediction prediction) {

    /** Expected behaviour of the entry method. */
    public sealed interface Prediction {}

    /**
     * Normal return.
     *
     * @param value a boxed primitive, a primitive array, null (also for {@code void}), {@link
     *     SomeObject} or {@link NotPredicted}
     */
    public record Returns(Object value) implements Prediction {}

    /** Abrupt termination by an uncaught exception. */
    public record Throws(String exceptionClass, Origin origin) implements Prediction {

        /**
         * Whether the exception indicates a defect. Exceptions that the application creates on
         * purpose, except for failed assertions, count as deliberate rejection of the input.
         */
        public boolean isBug() {
            return origin.implicit() || exceptionClass.equals("java/lang/AssertionError");
        }
    }

    /**
     * The path exceeded a limit, so the method may never return. This is only a suspicion until the
     * replay shows it.
     *
     * @param recursion whether the call depth was exceeded rather than the length of the path
     */
    public record Diverges(boolean recursion, Origin origin) implements Prediction {}

    /** Stands for a returned object whose contents are not compared. */
    public record SomeObject() {}

    /** Stands for a result that the engine does not know, such as a floating-point number. */
    public record NotPredicted() {}

    public boolean isBug() {
        return prediction instanceof Diverges || prediction instanceof Throws t && t.isBug();
    }
}
