package symprobe.solver;

import com.microsoft.z3.BoolExpr;
import com.microsoft.z3.Context;
import com.microsoft.z3.Model;
import com.microsoft.z3.Params;
import com.microsoft.z3.Solver;
import com.microsoft.z3.Status;
import java.util.ArrayList;
import java.util.List;

/**
 * Incremental satisfiability checks for path conditions.
 *
 * <p>The Z3 assertion stack mirrors the most recently checked path, one level per constraint. A new
 * query only pops back to the common prefix, so neighbouring paths reuse most of the work.
 */
public final class PathSolver {

    private final Solver solver;
    private final List<PathCondition> asserted = new ArrayList<>();
    private int queries;
    private int unknowns;

    public PathSolver(Context context, int timeoutMillis) {
        solver = context.mkSolver();
        Params params = context.mkParams();
        params.add("timeout", timeoutMillis);
        solver.setParameters(params);
    }

    /** Checks {@code path && extra[0] && extra[1] && ...}. */
    public Result check(PathCondition path, BoolExpr... extra) {
        align(path);
        queries++;
        solver.push();
        try {
            solver.add(extra);
            Status status = solver.check();
            return switch (status) {
                case SATISFIABLE -> new Result(status, solver.getModel());
                case UNSATISFIABLE -> new Result(status, null);
                case UNKNOWN -> {
                    unknowns++;
                    yield new Result(status, null);
                }
            };
        } finally {
            solver.pop();
        }
    }

    private void align(PathCondition path) {
        PathCondition[] chain = new PathCondition[path.size()];
        for (PathCondition p = path; p.size() > 0; p = p.parent()) {
            chain[p.size() - 1] = p;
        }
        int common = 0;
        while (common < chain.length && common < asserted.size()
                && chain[common] == asserted.get(common)) {
            common++;
        }
        if (asserted.size() > common) {
            solver.pop(asserted.size() - common);
            asserted.subList(common, asserted.size()).clear();
        }
        for (int i = common; i < chain.length; i++) {
            solver.push();
            solver.add(new BoolExpr[] {chain[i].constraint()});
            asserted.add(chain[i]);
        }
    }

    public int queries() {
        return queries;
    }

    /** Number of queries Z3 gave up on; the affected paths are not explored. */
    public int unknowns() {
        return unknowns;
    }

    /** Outcome of a query; {@code model} is only present if it is satisfiable. */
    public record Result(Status status, Model model) {

        public boolean isSat() {
            return status == Status.SATISFIABLE;
        }

        public boolean isUnsat() {
            return status == Status.UNSATISFIABLE;
        }
    }
}
