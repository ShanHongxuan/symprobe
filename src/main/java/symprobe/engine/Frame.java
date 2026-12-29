package symprobe.engine;

import com.microsoft.z3.BitVecExpr;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import symprobe.engine.Value.IntValue;
import symprobe.engine.Value.LongValue;
import symprobe.engine.Value.RefValue;
import symprobe.engine.Value.UnknownValue;
import symprobe.program.MethodCode;

/** One activation of a method. */
final class Frame {

    final MethodCode method;
    /** Whether this frame runs a static initializer that interrupted the frame below. */
    final boolean initializer;
    /** Index of the instruction being executed; still valid while a callee is running. */
    int current;
    /** Index of the instruction to execute next. */
    int next;

    private final Value[] locals;
    private final List<Value> stack;
    private final Map<Integer, Integer> decisions;

    Frame(MethodCode method, boolean initializer) {
        this.method = method;
        this.initializer = initializer;
        this.locals = new Value[method.node().maxLocals];
        this.stack = new ArrayList<>(method.node().maxStack);
        this.decisions = new HashMap<>();
    }

    private Frame(Frame other) {
        this.method = other.method;
        this.initializer = other.initializer;
        this.current = other.current;
        this.next = other.next;
        this.locals = other.locals.clone();
        this.stack = new ArrayList<>(other.stack);
        this.decisions = new HashMap<>(other.decisions);
    }

    Frame copy() {
        return new Frame(this);
    }

    /** Stores the arguments in the first local variables, as the JVM does on a call. */
    void passArguments(List<Value> arguments) {
        int slot = 0;
        for (Value argument : arguments) {
            locals[slot] = argument;
            slot += argument.words();
        }
    }

    Value local(int slot) {
        return locals[slot];
    }

    void setLocal(int slot, Value value) {
        locals[slot] = value;
    }

    // ---- operand stack --------------------------------------------------------------------------

    void push(Value value) {
        stack.add(value);
    }

    void pushInt(BitVecExpr value) {
        stack.add(new IntValue(value));
    }

    void pushLong(BitVecExpr value) {
        stack.add(new LongValue(value));
    }

    Value pop() {
        return stack.remove(stack.size() - 1);
    }

    BitVecExpr popInt() {
        return known(IntValue.class, pop()).expr();
    }

    BitVecExpr popLong() {
        return known(LongValue.class, pop()).expr();
    }

    RefValue popRef() {
        return known(RefValue.class, pop());
    }

    /** Pops the given number of values and returns them in the order in which they were pushed. */
    List<Value> popMany(int count) {
        List<Value> top = stack.subList(stack.size() - count, stack.size());
        List<Value> result = List.copyOf(top);
        top.clear();
        return result;
    }

    /** Pops values that together take the given number of slots, in the order of pushing. */
    List<Value> popWords(int words) {
        int count = 0;
        for (int left = words; left > 0; count++) {
            left -= peek(count).words();
        }
        return popMany(count);
    }

    void pushAll(List<Value> values) {
        stack.addAll(values);
    }

    /** The value {@code depth} entries below the top of the stack. */
    Value peek(int depth) {
        return stack.get(stack.size() - 1 - depth);
    }

    BitVecExpr peekInt(int depth) {
        return known(IntValue.class, peek(depth)).expr();
    }

    RefValue peekRef(int depth) {
        return known(RefValue.class, peek(depth));
    }

    /** Every use of an operand passes through here, so unknown values cannot be used by accident. */
    private static <T extends Value> T known(Class<T> type, Value value) {
        if (value instanceof UnknownValue unknown) {
            throw new UnsupportedFeatureException(unknown.reason());
        }
        return type.cast(value);
    }

    BitVecExpr peekLong(int depth) {
        return known(LongValue.class, peek(depth)).expr();
    }

    void replace(int depth, Value value) {
        stack.set(stack.size() - 1 - depth, value);
    }

    /** Replaces all occurrences of an {@code int} expression in this frame by an equal one. */
    void substitute(BitVecExpr expression, BitVecExpr replacement) {
        Value value = new IntValue(replacement);
        UnaryOperator<Value> update = v ->
                v instanceof IntValue i && i.expr().equals(expression) ? value : v;
        stack.replaceAll(update);
        Arrays.asList(locals).replaceAll(update);
    }

    void clearStack() {
        stack.clear();
    }

    // ---- control flow ---------------------------------------------------------------------------

    /** Executes the current instruction again; its operands must still be on the stack. */
    void retry() {
        next = current;
    }

    /** Counts a symbolic decision at the current instruction and returns the number so far. */
    int countDecision() {
        return decisions.merge(current, 1, Integer::sum);
    }
}
