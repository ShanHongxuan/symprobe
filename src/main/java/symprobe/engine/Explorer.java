package symprobe.engine;

import com.microsoft.z3.BitVecExpr;
import com.microsoft.z3.Context;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.objectweb.asm.Type;
import symprobe.engine.HeapObject.Instance;
import symprobe.engine.HeapObject.PrimitiveArray;
import symprobe.engine.Outcome.Abandoned;
import symprobe.engine.Outcome.Threw;
import symprobe.engine.Value.IntValue;
import symprobe.engine.Value.LongValue;
import symprobe.engine.Value.RefValue;
import symprobe.program.MethodCode;
import symprobe.program.MethodCode.BranchEdge;
import symprobe.program.ProgramModel;
import symprobe.solver.BitVectors;
import symprobe.solver.PathCondition;
import symprobe.solver.PathSolver;

/** Explores the paths of an entry method and selects a small set of test cases from them. */
public final class Explorer {

    /** How many possibly infinite paths are tried out for each position in the program. */
    private static final int MAX_SUSPECTS = 5;

    private final ProgramModel program;
    private final Limits limits;
    private final Strategy strategy;

    public Explorer(ProgramModel program, Limits limits, Strategy strategy) {
        this.program = program;
        this.limits = limits;
        this.strategy = strategy;
    }

    public Exploration explore(EntryPoint entry) {
        try (Context context = new Context()) {
            return new Run(entry, context).explore();
        }
    }

    /** State of a single exploration. */
    private final class Run {
        private final EntryPoint entry;
        private final BitVectors bits;
        private final PathSolver solver;
        private final PathOperations paths;
        private final Interpreter interpreter;
        private final SearchStrategy pending = strategy.create();
        private final Set<BranchEdge> covered = new HashSet<>();
        private final Set<Threw> failures = new HashSet<>();
        private final List<State> selected = new ArrayList<>();
        private final Map<String, Integer> abandoned = new TreeMap<>();
        /** Number of possibly infinite paths by the position where they were given up. */
        private final Map<Origin, Integer> suspects = new HashMap<>();
        private int finished;

        Run(EntryPoint entry, Context context) {
            this.entry = entry;
            this.bits = new BitVectors(context);
            this.solver = new PathSolver(context, (int) limits.solverTimeout().toMillis());
            this.paths = new PathOperations(program, bits, solver, limits);
            this.interpreter = new Interpreter(program, bits, paths, limits);
        }

        Exploration explore() {
            long start = System.nanoTime();
            long deadline = start + limits.timeBudget().toNanos();
            addInitialStates(0, new ArrayList<>());
            boolean inTime = true;
            while (inTime && finished < limits.maxPaths()) {
                State state = pending.next();
                if (state == null) {
                    break;
                }
                inTime = follow(state, deadline);
            }

            int timeouts = solver.unknowns();
            InputConcretizer concretizer = new InputConcretizer(bits, solver);
            List<PathCase> cases =
                    selected.stream().map(s -> concretizer.concretize(s, entry)).toList();
            Set<BranchEdge> all = new HashSet<>();
            for (MethodCode method : interpreter.enteredMethods()) {
                all.addAll(method.branchEdges());
            }
            return new Exploration(entry, cases, new Exploration.Statistics(
                    finished, abandoned, pending.size(), covered.size(), all.size(),
                    solver.queries(), timeouts, Duration.ofNanos(System.nanoTime() - start)));
        }

        /** Runs a path until it ends or splits; returns false if the time is up. */
        private boolean follow(State state, long deadline) {
            while (state.outcome == null) {
                interpreter.step(state);
                List<State> forks = paths.drainForks();
                if (!forks.isEmpty()) {
                    forks.forEach(this::schedule);
                    schedule(state);
                    return System.nanoTime() < deadline;
                }
                if (state.steps % 1024 == 0 && System.nanoTime() >= deadline) {
                    pending.add(state);
                    return false;
                }
            }
            finish(state);
            return System.nanoTime() < deadline;
        }

        private void schedule(State state) {
            if (state.outcome == null) {
                pending.add(state);
            } else {
                finish(state);
            }
        }

        private void finish(State state) {
            if (state.outcome instanceof Abandoned a) {
                abandoned.merge(a.reason(), 1, Integer::sum);
                if (a.suggestsDivergence()
                        && suspects.merge(PathOperations.divergencePosition(state), 1, Integer::sum)
                                <= MAX_SUSPECTS) {
                    selected.add(state);
                }
                return;
            }
            finished++;
            boolean newBranch = covered.addAll(state.edges);
            boolean newFailure = state.outcome instanceof Threw threw && failures.add(threw);
            if (newBranch || newFailure || selected.isEmpty()) {
                selected.add(state);
            }
        }

        // ---- initial states ---------------------------------------------------------------------

        /** Chooses for each array parameter whether it is null, then creates the states. */
        private void addInitialStates(int parameter, List<Input> inputs) {
            List<Type> types = entry.parameterTypes();
            if (parameter == types.size()) {
                pending.add(initialState(inputs));
                return;
            }
            Type type = types.get(parameter);
            List<Input> alternatives = new ArrayList<>();
            if (type.getSort() != Type.ARRAY) {
                int width = type == Type.LONG_TYPE ? Long.SIZE : Integer.SIZE;
                alternatives.add(new Input.Scalar(type, bits.variable("p" + parameter, width)));
            } else {
                char element = type.getElementType().getDescriptor().charAt(0);
                alternatives.add(new Input.Array(new PrimitiveArray(element,
                        bits.variable("p" + parameter + ".length", Integer.SIZE),
                        bits.arrayVariable("p" + parameter, limits.maxArrayLength(),
                                PrimitiveArray.elementBits(element)))));
                if (limits.nullable()) {
                    alternatives.add(new Input.Null());
                }
            }
            for (Input alternative : alternatives) {
                inputs.add(alternative);
                addInitialStates(parameter + 1, inputs);
                inputs.remove(inputs.size() - 1);
            }
        }

        private State initialState(List<Input> inputs) {
            PathCondition path = PathCondition.TRUE;
            for (Input input : inputs) {
                path = constrain(path, input);
            }
            State state = new State(inputs, path, solver.check(path).model());
            List<Value> arguments = new ArrayList<>();
            Value receiver = null;
            String owner = entry.method().owner().name;
            if (entry.constructor() != null) {
                receiver = state.allocate(new Instance(owner));
                arguments.add(receiver);
            }
            for (Input input : inputs) {
                arguments.add(toValue(state, input));
            }
            // The frames run in reverse order: static initializers, constructor, entry method.
            interpreter.enter(state, entry.method(), arguments);
            if (receiver != null) {
                interpreter.enter(state, entry.constructor(), List.of(receiver));
            }
            paths.initialize(state, owner);
            return state;
        }

        private Value toValue(State state, Input input) {
            if (input instanceof Input.Scalar scalar) {
                return scalar.type() == Type.LONG_TYPE
                        ? new LongValue(scalar.variable()) : new IntValue(scalar.variable());
            } else if (input instanceof Input.Array array) {
                return state.allocate(array.initial());
            }
            return RefValue.NULL;
        }

        /** Adds the range of narrow types and the maximum array length. */
        private PathCondition constrain(PathCondition path, Input input) {
            if (input instanceof Input.Scalar scalar) {
                BitVecExpr v = scalar.variable();
                return switch (scalar.type().getSort()) {
                    case Type.BOOLEAN -> path.and(bits.inRange(v, 0, 1));
                    case Type.BYTE -> path.and(bits.inRange(v, Byte.MIN_VALUE, Byte.MAX_VALUE));
                    case Type.SHORT -> path.and(bits.inRange(v, Short.MIN_VALUE, Short.MAX_VALUE));
                    case Type.CHAR -> path.and(bits.inRange(v, 0, Character.MAX_VALUE));
                    default -> path;
                };
            } else if (input instanceof Input.Array array) {
                PathCondition result =
                        path.and(bits.inRange(array.initial().length(), 0, limits.maxArrayLength()));
                if (array.initial().element() == 'Z') {
                    for (int i = 0; i < limits.maxArrayLength(); i++) {
                        result = result.and(bits.inRange(
                                bits.select(array.initial().contents(), bits.intConst(i)), 0, 1));
                    }
                }
                return result;
            }
            return path;
        }
    }
}
