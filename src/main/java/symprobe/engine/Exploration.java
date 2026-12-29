package symprobe.engine;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Result of exploring one entry method.
 *
 * @param entry the explored method
 * @param cases one case per path that covers a new branch or shows a new exception
 * @param statistics how thorough the exploration was
 */
public record Exploration(EntryPoint entry, List<PathCase> cases, Statistics statistics) {

    /**
     * Size and completeness of the search.
     *
     * @param paths number of paths followed to their end
     * @param abandoned number of paths given up, by reason
     * @param pending number of paths not started because time or path budget ran out
     * @param coveredBranches branch outcomes in application code taken by finished paths
     * @param totalBranches branch outcomes in all application methods that were entered
     * @param solverQueries number of satisfiability checks
     * @param solverTimeouts number of checks without an answer
     * @param elapsed total time
     */
    public record Statistics(
            int paths,
            Map<String, Integer> abandoned,
            int pending,
            int coveredBranches,
            int totalBranches,
            int solverQueries,
            int solverTimeouts,
            Duration elapsed) {

        /** Whether every feasible path within the input bounds was followed to its end. */
        public boolean isExhaustive() {
            return abandoned.isEmpty() && pending == 0 && solverTimeouts == 0;
        }
    }
}
