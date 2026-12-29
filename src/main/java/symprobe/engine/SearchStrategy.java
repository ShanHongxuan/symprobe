package symprobe.engine;

import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.PriorityQueue;
import java.util.Queue;
import java.util.Set;
import symprobe.program.MethodCode.BranchEdge;

/** Decides which pending path is explored next. */
interface SearchStrategy {

    void add(State state);

    /** Removes and returns the next state, or returns null if none is left. */
    State next();

    int size();

    /** Takes states in the order defined by a queue. */
    final class Queued implements SearchStrategy {
        private final Queue<State> pending;

        Queued(Queue<State> pending) {
            this.pending = pending;
        }

        @Override
        public void add(State state) {
            pending.add(state);
        }

        @Override
        public State next() {
            return pending.poll();
        }

        @Override
        public int size() {
            return pending.size();
        }
    }

    /** See {@link Strategy#COVERAGE}. */
    final class CoverageFirst implements SearchStrategy {
        private final Set<BranchEdge> explored = new HashSet<>();
        private final Deque<State> promising = new ArrayDeque<>();
        private final Queue<State> others =
                new PriorityQueue<>(Comparator.comparingInt((State s) -> s.forks));

        @Override
        public void add(State state) {
            if (isPromising(state)) {
                promising.add(state);
            } else {
                others.add(state);
            }
        }

        @Override
        public State next() {
            State state;
            while ((state = promising.poll()) != null) {
                if (isPromising(state)) {
                    explored.add(state.lastEdge);
                    return state;
                }
                others.add(state); // another path took the same branch in the meantime
            }
            return others.poll();
        }

        private boolean isPromising(State state) {
            return state.lastEdge != null && !explored.contains(state.lastEdge);
        }

        @Override
        public int size() {
            return promising.size() + others.size();
        }
    }
}
