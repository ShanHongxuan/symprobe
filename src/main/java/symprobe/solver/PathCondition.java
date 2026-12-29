package symprobe.solver;

import com.microsoft.z3.BoolExpr;

/**
 * An immutable conjunction of constraints, stored as a linked list from the newest constraint to
 * the oldest one. Forked paths share their common prefix, which {@link PathSolver} exploits.
 */
public record PathCondition(PathCondition parent, BoolExpr constraint, int size) {

    /** The path condition that holds for every input. */
    public static final PathCondition TRUE = new PathCondition(null, null, 0);

    public PathCondition and(BoolExpr next) {
        return new PathCondition(this, next, size + 1);
    }

    // Identity semantics: two nodes are the same prefix only if they are the same object.
    @Override
    public boolean equals(Object other) {
        return this == other;
    }

    @Override
    public int hashCode() {
        return System.identityHashCode(this);
    }
}
