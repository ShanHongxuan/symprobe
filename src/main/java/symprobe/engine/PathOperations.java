package symprobe.engine;

import com.microsoft.z3.BitVecExpr;
import com.microsoft.z3.BoolExpr;
import com.microsoft.z3.Expr;
import com.microsoft.z3.Model;
import java.util.ArrayList;
import java.util.List;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import symprobe.engine.HeapObject.Instance;
import symprobe.engine.Outcome.Abandoned;
import symprobe.engine.Outcome.Threw;
import symprobe.engine.Value.IntValue;
import symprobe.engine.Value.RefValue;
import symprobe.engine.Value.UnknownValue;
import symprobe.program.ProgramModel;
import symprobe.solver.BitVectors;
import symprobe.solver.PathSolver;

/**
 * Primitives that split paths or transfer control: branches, runtime checks, exceptions and class
 * initialization.
 *
 * <p>Every operation works on the given state in place. When a path splits, the given state keeps
 * one alternative and a copy with the other one is queued in {@link #drainForks()}.
 */
final class PathOperations {

    /** Continues one side of a split. */
    @FunctionalInterface
    interface Continuation {
        void accept(State state, boolean conditionHolds);
    }

    private final ProgramModel program;
    private final BitVectors bits;
    private final PathSolver solver;
    private final Limits limits;
    private List<State> forks = new ArrayList<>();
    private int definitions;

    PathOperations(ProgramModel program, BitVectors bits, PathSolver solver, Limits limits) {
        this.program = program;
        this.bits = bits;
        this.solver = solver;
        this.limits = limits;
    }

    /** Returns and forgets the states created by splits since the last call. */
    List<State> drainForks() {
        if (forks.isEmpty()) {
            return List.of();
        }
        List<State> result = forks;
        forks = new ArrayList<>();
        return result;
    }

    // ---- splitting ------------------------------------------------------------------------------

    /** Continues with every feasible value of the condition. */
    void branch(State s, BoolExpr condition, Continuation continuation) {
        split(s, condition, true, continuation);
    }

    /** Like {@link #branch}, but does not count towards the loop bound. */
    void branchUnbounded(State s, BoolExpr condition, Continuation continuation) {
        split(s, condition, false, continuation);
    }

    private void split(State s, BoolExpr condition, boolean bounded, Continuation continuation) {
        boolean symbolic = !condition.isTrue() && !condition.isFalse();
        if (bounded && symbolic && s.top().countDecision() > limits.loopBound()) {
            s.outcome = Abandoned.LOOP_BOUND;
            return;
        }
        Decision decision = decide(s, condition);
        if (decision.ifTrue == null && decision.ifFalse == null) {
            s.outcome = Abandoned.SOLVER;
        } else if (decision.ifTrue != null && decision.ifFalse != null) {
            s.forks++;
            State other = s.copy();
            other.assume(condition, decision.ifTrue);
            s.assume(bits.not(condition), decision.ifFalse);
            forks.add(other);
            continuation.accept(other, true);
            continuation.accept(s, false);
        } else {
            boolean holds = decision.ifTrue != null;
            if (!decision.implied) {
                s.assume(holds ? condition : bits.not(condition),
                        holds ? decision.ifTrue : decision.ifFalse);
            }
            continuation.accept(s, holds);
        }
    }

    /**
     * Solutions of the path with the condition and with its negation; null where there is none.
     * {@code implied} means that the path condition alone already determines the condition.
     */
    private record Decision(Model ifTrue, Model ifFalse, boolean implied) {}

    private Decision decide(State s, BoolExpr condition) {
        if (condition.isTrue()) {
            return new Decision(s.witness, null, true);
        } else if (condition.isFalse()) {
            return new Decision(null, s.witness, true);
        }
        // The known solution already settles one side, so usually a single query is enough.
        Expr<?> known = s.witness.eval(condition, true);
        BoolExpr negation = bits.not(condition);
        if (known.isTrue()) {
            PathSolver.Result other = solver.check(s.path, negation);
            return new Decision(s.witness, other.model(), other.isUnsat());
        } else if (known.isFalse()) {
            PathSolver.Result other = solver.check(s.path, condition);
            return new Decision(other.model(), s.witness, other.isUnsat());
        }
        PathSolver.Result positive = solver.check(s.path, condition);
        PathSolver.Result negative = solver.check(s.path, negation);
        return new Decision(positive.model(), negative.model(),
                positive.isUnsat() || negative.isUnsat());
    }

    /**
     * Performs a runtime check of the JVM. If {@code failure} is possible, that side of the path
     * throws the exception.
     *
     * @return whether the given state passed the check and may complete the instruction
     */
    boolean check(State s, BoolExpr failure, String exceptionClass) {
        boolean[] passed = {true};
        split(s, failure, false, (state, fails) -> {
            if (fails) {
                raise(state, exceptionClass);
                passed[0] &= state != s;
            }
        });
        return passed[0] && s.outcome == null;
    }

    /** Performs the bounds check of an array access. */
    boolean checkIndex(State s, BitVecExpr index, BitVecExpr length) {
        BoolExpr outside = bits.or(bits.less(index, bits.intConst(0)), bits.lessOrEqual(length, index));
        return check(s, outside, "java/lang/ArrayIndexOutOfBoundsException");
    }

    /** Throws a {@code NullPointerException} if the reference is null. */
    boolean checkNotNull(State s, RefValue ref) {
        if (ref.isNull()) {
            raise(s, "java/lang/NullPointerException");
            return false;
        }
        return true;
    }

    /**
     * Makes the {@code int} at the given stack depth constant. Other possible values are explored
     * by re-executing the current instruction, so nothing may have been popped yet.
     *
     * @return whether the given state may complete the instruction
     */
    boolean concretize(State s, int depth) {
        BitVecExpr value = s.top().peekInt(depth);
        if (BitVectors.isConstant(value)) {
            return true;
        }
        BitVecExpr choice = bits.intConst((int) BitVectors.evaluate(s.witness, value));
        split(s, bits.not(bits.equal(value, choice)), true, (state, differs) -> {
            if (differs) {
                state.top().retry();
            } else {
                state.top().substitute(value, choice);
            }
        });
        return s.outcome == null;
    }

    /**
     * Simplifies the array index at the given stack depth, which must be within bounds already.
     *
     * <p>If only a few elements are possible, each of them gets its own path: programs often compute
     * the next index from the current one, and constants keep these formulas small. Otherwise the
     * index stays symbolic. As for {@link #concretize}, nothing may have been popped yet.
     *
     * @return whether the given state may complete the instruction
     */
    boolean resolveIndex(State s, int depth) {
        BitVecExpr index = s.top().peekInt(depth);
        if (BitVectors.isConstant(index)) {
            return true;
        }
        BoolExpr large = bits.lessOrEqual(bits.intConst(limits.maxArrayLength()), index);
        if (solver.check(s.path, large).isUnsat()) {
            return concretize(s, depth);
        }
        BitVecExpr name = define(s, index);
        if (name != null) {
            s.top().replace(depth, new IntValue(name));
        }
        return name != null;
    }

    /**
     * Introduces a variable for an expression and returns it. Array accesses with a symbolic index
     * are case distinctions; without names, nesting them would let formulas grow exponentially.
     *
     * @return the variable, or null if the path had to be abandoned
     */
    BitVecExpr define(State s, BitVecExpr expression) {
        if (BitVectors.isConstant(expression) || BitVectors.isVariable(expression)) {
            return expression;
        }
        BitVecExpr name = bits.variable("t" + definitions++, expression.getSortSize());
        BoolExpr definition = bits.equal(name, expression);
        PathSolver.Result result = solver.check(s.path, definition);
        if (!result.isSat()) {
            s.outcome = Abandoned.SOLVER;
            return null;
        }
        s.assume(definition, result.model());
        return name;
    }

    // ---- exceptions -----------------------------------------------------------------------------

    /** Throws a new exception on behalf of the JVM. */
    void raise(State s, String exceptionClass) {
        RefValue exception = s.allocate(new Instance(exceptionClass));
        Origin site = originOf(s, exception);
        s.origins.put(exception.address(),
                new Origin(site.className(), site.method(), site.line(), true));
        throwException(s, exception);
    }

    /** Records the stack trace of an exception whose constructor is running. */
    void recordOrigin(State s, RefValue exception) {
        s.origins.put(exception.address(), originOf(s, exception));
    }

    private static Origin originOf(State s, RefValue exception) {
        boolean inLibrary = false;
        for (int i = s.frames.size() - 1; i >= 0; i--) {
            Frame f = s.frames.get(i);
            boolean constructsException = f.method.node().name.equals("<init>")
                    && exception.equals(f.local(0));
            if (constructsException) {
                continue;
            }
            if (f.method.isApplication()) {
                return new Origin(f.method.owner().name, f.method.node().name,
                        f.method.line(f.current), inLibrary);
            }
            inLibrary = true;
        }
        throw new IllegalStateException("no application frame on the call stack");
    }

    /** Unwinds the call stack to the closest matching handler. */
    void throwException(State s, RefValue exception) {
        String type = s.deref(exception).type();
        while (!s.frames.isEmpty()) {
            Frame f = s.top();
            for (TryCatchBlockNode block : f.method.node().tryCatchBlocks) {
                if (f.method.indexOf(block.start) <= f.current
                        && f.current < f.method.indexOf(block.end)
                        && (block.type == null || program.isSubtype(type, block.type))) {
                    f.clearStack();
                    f.push(exception);
                    f.next = f.method.indexOf(block.handler);
                    return;
                }
            }
            if (f.initializer) {
                s.outcome = new Abandoned("exception in a static initializer");
                return;
            }
            s.frames.remove(s.frames.size() - 1);
        }
        s.outcome = new Threw(type, s.origins.get(exception.address()));
    }

    /** The code that is probably responsible for a path that exceeded a limit. */
    static Origin divergencePosition(State s) {
        if (s.outcome != Abandoned.CALL_DEPTH) {
            for (int i = s.frames.size() - 1; i >= 0; i--) {
                Frame f = s.frames.get(i);
                int line = f.method.isApplication() ? f.method.loopLine(f.current) : -1;
                if (line > 0) {
                    return new Origin(f.method.owner().name, f.method.node().name, line, true);
                }
            }
        }
        return originOf(s, RefValue.NULL);
    }

    // ---- class initialization -------------------------------------------------------------------

    /**
     * Starts the static initializers of a class and its superclasses unless they already ran.
     *
     * @return whether initializers were started; the current instruction then runs again afterwards
     */
    boolean initialize(State s, String className) {
        Frame interrupted = s.frames.isEmpty() ? null : s.top();
        boolean started = false;
        for (ClassNode c = program.find(className).orElse(null); c != null;
                c = program.superClass(c)) {
            if (!runsInitializer(c.name) || !s.initialized.add(c.name)) {
                continue;
            }
            for (MethodNode m : c.methods) {
                if (m.name.equals("<clinit>")) {
                    // Superclasses are visited later and thus run first.
                    s.frames.add(new Frame(program.code(c, m), true));
                    started = true;
                }
            }
        }
        if (started && interrupted != null) {
            interrupted.retry();
        }
        return started;
    }

    /**
     * Gives up on the innermost running static initializer after it reached unsupported code. Fields
     * that it could still have changed become unknown, so only paths that use them are lost.
     *
     * @return false if no static initializer is running
     */
    boolean abortInitializer(State s) {
        int position = s.frames.size() - 1;
        while (position >= 0 && !s.frames.get(position).initializer) {
            position--;
        }
        if (position < 0) {
            return false;
        }
        ClassNode c = s.frames.get(position).method.owner();
        s.frames.subList(position, s.frames.size()).clear();
        for (FieldNode field : c.fields) {
            String key = c.name + "." + field.name;
            boolean complete = field.value != null || s.statics.containsKey(key)
                    && (field.access & Opcodes.ACC_FINAL) != 0 && field.desc.length() == 1;
            if ((field.access & Opcodes.ACC_STATIC) != 0 && !complete) {
                int words = field.desc.equals("J") || field.desc.equals("D") ? 2 : 1;
                s.statics.put(key, new UnknownValue(words, field.desc.length() > 1,
                        "static field " + key.replace('/', '.')));
            }
        }
        return true;
    }

    /** JDK classes outside {@code java.util} depend on native code during initialization. */
    boolean runsInitializer(String className) {
        return program.isApplication(className) || className.startsWith("java/util/");
    }
}
