package symprobe.report;

import symprobe.engine.Origin;
import symprobe.engine.PathCase;
import symprobe.engine.PathCase.Diverges;
import symprobe.engine.PathCase.Throws;

/**
 * A defect as shown to the user.
 *
 * @param kind simple name of the exception, or {@code InfiniteLoop}
 * @param origin position in the program
 */
public record Bug(String kind, Origin origin) {

    static Bug of(PathCase testCase) {
        if (testCase.prediction() instanceof Diverges d) {
            return new Bug(d.recursion() ? "StackOverflowError" : "InfiniteLoop", d.origin());
        } else if (testCase.prediction() instanceof Throws t) {
            return new Bug(JavaSource.simpleName(t.exceptionClass()), t.origin());
        }
        throw new IllegalArgumentException("not a bug: " + testCase);
    }
}
