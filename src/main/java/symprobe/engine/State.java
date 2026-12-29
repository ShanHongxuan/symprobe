package symprobe.engine;

import com.microsoft.z3.BoolExpr;
import com.microsoft.z3.Model;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import symprobe.engine.Value.RefValue;
import symprobe.program.MethodCode.BranchEdge;
import symprobe.solver.PathCondition;

/** Everything that distinguishes one execution path from another. */
final class State {

    /** Initial values of the entry parameters. */
    final List<Input> inputs;
    /** Call stack, innermost frame last. */
    final List<Frame> frames;
    final Map<Integer, HeapObject> heap;
    /** Static fields by {@link symprobe.program.ProgramModel.ResolvedField#key()}. */
    final Map<String, Value> statics;
    /** Classes whose static initializer has been started. */
    final Set<String> initialized;
    /** Where each exception object on the heap was created. */
    final Map<Integer, Origin> origins;
    /** Branch outcomes taken in application code. */
    final Set<BranchEdge> edges;

    PathCondition path;
    /** A solution of {@link #path}; proves that the path is feasible. */
    Model witness;
    /** The branch outcome taken most recently, or null. */
    BranchEdge lastEdge;
    /** Set once the path has ended. */
    Outcome outcome;
    int steps;
    int forks;

    State(List<Input> inputs, PathCondition path, Model witness) {
        this.inputs = List.copyOf(inputs);
        this.frames = new ArrayList<>();
        this.heap = new HashMap<>();
        this.statics = new HashMap<>();
        this.initialized = new HashSet<>();
        this.origins = new HashMap<>();
        this.edges = new HashSet<>();
        this.path = path;
        this.witness = witness;
    }

    private State(State other) {
        this.inputs = other.inputs;
        this.frames = new ArrayList<>(other.frames.size());
        other.frames.forEach(f -> frames.add(f.copy()));
        this.heap = new HashMap<>(other.heap);
        this.statics = new HashMap<>(other.statics);
        this.initialized = new HashSet<>(other.initialized);
        this.origins = new HashMap<>(other.origins);
        this.edges = new HashSet<>(other.edges);
        this.path = other.path;
        this.witness = other.witness;
        this.lastEdge = other.lastEdge;
        this.outcome = other.outcome;
        this.steps = other.steps;
        this.forks = other.forks;
    }

    State copy() {
        return new State(this);
    }

    Frame top() {
        return frames.get(frames.size() - 1);
    }

    RefValue allocate(HeapObject object) {
        int address = heap.size() + 1;
        heap.put(address, object);
        return new RefValue(address);
    }

    HeapObject deref(RefValue ref) {
        return heap.get(ref.address());
    }

    void update(RefValue ref, HeapObject object) {
        heap.put(ref.address(), object);
    }

    /** Adds a constraint together with a solution of the extended path condition. */
    void assume(BoolExpr constraint, Model solution) {
        path = path.and(constraint);
        witness = solution;
    }
}
