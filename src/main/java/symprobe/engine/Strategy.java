package symprobe.engine;

import java.util.ArrayDeque;
import java.util.Collections;

/** Order in which pending paths are explored. */
public enum Strategy {

    /** Paths that just took an unexplored branch first, then those with the fewest splits. */
    COVERAGE {
        @Override
        SearchStrategy create() {
            return new SearchStrategy.CoverageFirst();
        }
    },

    /** Oldest path first. */
    BFS {
        @Override
        SearchStrategy create() {
            return new SearchStrategy.Queued(new ArrayDeque<>());
        }
    },

    /** Most recent path first; keeps the fewest paths in memory. */
    DFS {
        @Override
        SearchStrategy create() {
            return new SearchStrategy.Queued(Collections.asLifoQueue(new ArrayDeque<>()));
        }
    };

    abstract SearchStrategy create();
}
