package symprobe.engine;

import static org.objectweb.asm.Opcodes.*;

import com.microsoft.z3.BitVecExpr;
import com.microsoft.z3.BoolExpr;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.IincInsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MultiANewArrayInsnNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;
import symprobe.engine.HeapObject.FloatingPointArray;
import symprobe.engine.HeapObject.Instance;
import symprobe.engine.HeapObject.Opaque;
import symprobe.engine.HeapObject.PrimitiveArray;
import symprobe.engine.HeapObject.ReferenceArray;
import symprobe.engine.Outcome.Abandoned;
import symprobe.engine.Outcome.Returned;
import symprobe.engine.Value.IntValue;
import symprobe.engine.Value.LongValue;
import symprobe.engine.Value.RefValue;
import symprobe.engine.Value.UnknownValue;
import symprobe.program.MethodCode;
import symprobe.program.MethodCode.BranchEdge;
import symprobe.program.ProgramModel;
import symprobe.program.ProgramModel.ResolvedField;
import symprobe.solver.BitVectors;

/** Executes single JVM instructions on symbolic states. */
final class Interpreter {

    private static final String NEGATIVE_ARRAY_SIZE = "java/lang/NegativeArraySizeException";
    /** Longest array of references the engine is willing to represent element by element. */
    private static final int MAX_REFERENCE_ARRAY = 10_000;

    private final ProgramModel program;
    private final BitVectors bits;
    private final PathOperations paths;
    private final LibraryModels library;
    private final Limits limits;
    private final Set<MethodCode> enteredMethods = new HashSet<>();

    Interpreter(ProgramModel program, BitVectors bits, PathOperations paths, Limits limits) {
        this.program = program;
        this.bits = bits;
        this.paths = paths;
        this.library = new LibraryModels(program, bits, paths);
        this.limits = limits;
    }

    /** Application methods that were called on any path. */
    Set<MethodCode> enteredMethods() {
        return Collections.unmodifiableSet(enteredMethods);
    }

    /**
     * Executes one instruction in place. {@link State#outcome} is set if the path ends; additional
     * paths are queued in {@link PathOperations#drainForks()}.
     */
    void step(State s) {
        if (++s.steps > limits.maxSteps()) {
            s.outcome = Abandoned.STEP_LIMIT;
            return;
        }
        Frame f = s.top();
        f.current = f.next++;
        AbstractInsnNode insn = f.method.instruction(f.current);
        try {
            if (insn.getOpcode() >= 0) { // labels, line numbers and frames are pseudo instructions
                execute(s, f, insn);
            }
        } catch (UnsupportedFeatureException e) {
            if (!paths.abortInitializer(s)) {
                s.outcome = new Abandoned("unsupported: " + e.getMessage());
            }
        }
    }

    private void execute(State s, Frame f, AbstractInsnNode insn) {
        int opcode = insn.getOpcode();
        switch (opcode) {
            case NOP -> { }
            case ACONST_NULL -> f.push(RefValue.NULL);
            case ICONST_M1, ICONST_0, ICONST_1, ICONST_2, ICONST_3, ICONST_4, ICONST_5 ->
                    f.pushInt(bits.intConst(opcode - ICONST_0));
            case LCONST_0, LCONST_1 -> f.pushLong(bits.constant(opcode - LCONST_0, Long.SIZE));
            case BIPUSH, SIPUSH -> f.pushInt(bits.intConst(((IntInsnNode) insn).operand));
            case LDC -> loadConstant(s, f, ((LdcInsnNode) insn).cst);

            case FCONST_0, FCONST_1, FCONST_2 -> f.push(UnknownValue.floatingPoint(1));
            case DCONST_0, DCONST_1 -> f.push(UnknownValue.floatingPoint(2));

            case ILOAD, LLOAD, ALOAD, FLOAD, DLOAD -> f.push(f.local(((VarInsnNode) insn).var));
            case ISTORE, LSTORE, ASTORE, FSTORE, DSTORE -> f.setLocal(((VarInsnNode) insn).var, f.pop());
            case IINC -> {
                IincInsnNode iinc = (IincInsnNode) insn;
                BitVecExpr old = ((IntValue) f.local(iinc.var)).expr();
                f.setLocal(iinc.var, new IntValue(bits.add(old, bits.intConst(iinc.incr))));
            }

            case POP -> f.pop();
            case POP2 -> f.popWords(2);
            case DUP -> duplicate(f, 1, 0);
            case DUP_X1 -> duplicate(f, 1, 1);
            case DUP_X2 -> duplicate(f, 1, 2);
            case DUP2 -> duplicate(f, 2, 0);
            case DUP2_X1 -> duplicate(f, 2, 1);
            case DUP2_X2 -> duplicate(f, 2, 2);
            case SWAP -> {
                Value top = f.pop();
                Value below = f.pop();
                f.push(top);
                f.push(below);
            }

            case IADD, ISUB, IMUL, IAND, IOR, IXOR, ISHL, ISHR, IUSHR -> {
                BitVecExpr b = f.popInt();
                BitVecExpr a = f.popInt();
                f.pushInt(arithmetic(opcode, a, b));
            }
            // For long instructions, the opcode is one higher than that of the int instruction.
            case LADD, LSUB, LMUL, LAND, LOR, LXOR -> {
                BitVecExpr b = f.popLong();
                BitVecExpr a = f.popLong();
                f.pushLong(arithmetic(opcode - 1, a, b));
            }
            case LSHL, LSHR, LUSHR -> {
                BitVecExpr distance = f.popInt();
                f.pushLong(arithmetic(opcode - 1, f.popLong(), distance));
            }
            case IDIV, IREM -> {
                if (checkDivisor(s, f.peekInt(0))) {
                    BitVecExpr b = f.popInt();
                    BitVecExpr a = f.popInt();
                    f.pushInt(opcode == IDIV ? bits.div(a, b) : bits.rem(a, b));
                }
            }
            case LDIV, LREM -> {
                if (checkDivisor(s, f.peekLong(0))) {
                    BitVecExpr b = f.popLong();
                    BitVecExpr a = f.popLong();
                    f.pushLong(opcode == LDIV ? bits.div(a, b) : bits.rem(a, b));
                }
            }
            case INEG -> f.pushInt(bits.negate(f.popInt()));
            case LNEG -> f.pushLong(bits.negate(f.popLong()));
            case LCMP -> {
                BitVecExpr b = f.popLong();
                BitVecExpr a = f.popLong();
                f.pushInt(bits.compare(a, b));
            }
            case I2L -> f.pushLong(bits.resize(f.popInt(), Long.SIZE, true));
            case L2I -> f.pushInt(bits.resize(f.popLong(), Integer.SIZE, true));
            case I2B -> f.pushInt(narrow(f.popInt(), Byte.SIZE, true));
            case I2S -> f.pushInt(narrow(f.popInt(), Short.SIZE, true));
            case I2C -> f.pushInt(narrow(f.popInt(), Character.SIZE, false));

            case FADD, FSUB, FMUL, FDIV, FREM -> replaceWithFloat(f, 2, 1);
            case DADD, DSUB, DMUL, DDIV, DREM -> replaceWithFloat(f, 2, 2);
            case FNEG, I2F, L2F, D2F -> replaceWithFloat(f, 1, 1);
            case DNEG, I2D, L2D, F2D -> replaceWithFloat(f, 1, 2);

            case GOTO -> f.next = f.method.indexOf(((JumpInsnNode) insn).label);
            case IFEQ, IFNE, IFLT, IFGE, IFGT, IFLE ->
                    jumpIf(s, insn, comparison(opcode - IFEQ, f.popInt(), bits.intConst(0)));
            case IF_ICMPEQ, IF_ICMPNE, IF_ICMPLT, IF_ICMPGE, IF_ICMPGT, IF_ICMPLE -> {
                BitVecExpr b = f.popInt();
                BitVecExpr a = f.popInt();
                jumpIf(s, insn, comparison(opcode - IF_ICMPEQ, a, b));
            }
            case IF_ACMPEQ, IF_ACMPNE -> {
                boolean same = sameObject(s, f.popRef(), f.popRef());
                jumpIf(s, insn, same == (opcode == IF_ACMPEQ));
            }
            case IFNULL, IFNONNULL -> jumpIf(s, insn, f.popRef().isNull() == (opcode == IFNULL));
            case TABLESWITCH -> {
                TableSwitchInsnNode table = (TableSwitchInsnNode) insn;
                List<Integer> keys = new ArrayList<>();
                for (int key = table.min; key < table.max; key++) {
                    keys.add(key);
                }
                keys.add(table.max); // outside the loop, as max + 1 may overflow
                switchOn(s, f.popInt(), keys, table.labels, table.dflt, 0);
            }
            case LOOKUPSWITCH -> {
                LookupSwitchInsnNode lookup = (LookupSwitchInsnNode) insn;
                switchOn(s, f.popInt(), lookup.keys, lookup.labels, lookup.dflt, 0);
            }

            case IRETURN, LRETURN, ARETURN, FRETURN, DRETURN -> returnFrom(s, f.pop());
            case RETURN -> returnFrom(s, null);
            case ATHROW -> {
                RefValue exception = f.popRef();
                if (paths.checkNotNull(s, exception)) {
                    paths.throwException(s, exception);
                }
            }

            case GETSTATIC -> getStatic(s, f, (FieldInsnNode) insn);
            case PUTSTATIC -> putStatic(s, f, (FieldInsnNode) insn);
            case GETFIELD -> getField(s, f, (FieldInsnNode) insn);
            case PUTFIELD -> putField(s, f, (FieldInsnNode) insn);

            case INVOKEVIRTUAL, INVOKESPECIAL, INVOKESTATIC, INVOKEINTERFACE ->
                    invoke(s, f, (MethodInsnNode) insn);
            case INVOKEDYNAMIC -> library.invokeDynamic(s, f, (InvokeDynamicInsnNode) insn);

            case NEW -> newObject(s, f, ((TypeInsnNode) insn).desc);
            case NEWARRAY -> newPrimitiveArray(s, f, ((IntInsnNode) insn).operand);
            case ANEWARRAY -> {
                String element = ((TypeInsnNode) insn).desc;
                newNestedArray(s, f, "[" + (element.startsWith("[") ? element : "L" + element + ";"), 1);
            }
            case MULTIANEWARRAY -> {
                MultiANewArrayInsnNode multi = (MultiANewArrayInsnNode) insn;
                newNestedArray(s, f, multi.desc, multi.dims);
            }
            case ARRAYLENGTH -> {
                RefValue array = f.popRef();
                if (paths.checkNotNull(s, array)) {
                    f.pushInt(library.lengthOf(s.deref(array)));
                }
            }
            case IALOAD, LALOAD, AALOAD, BALOAD, CALOAD, SALOAD, FALOAD, DALOAD ->
                     loadElement(s, f);
            case IASTORE, LASTORE, AASTORE, BASTORE, CASTORE, SASTORE, FASTORE, DASTORE ->
                     storeElement(s, f);

            case CHECKCAST -> {
                RefValue ref = f.peekRef(0);
                if (!ref.isNull()
                        && !program.isSubtype(s.deref(ref).type(), ((TypeInsnNode) insn).desc)) {
                    paths.raise(s, "java/lang/ClassCastException");
                }
            }
            case INSTANCEOF -> {
                RefValue ref = f.popRef();
                boolean holds = !ref.isNull()
                        && program.isSubtype(s.deref(ref).type(), ((TypeInsnNode) insn).desc);
                f.pushInt(bits.intConst(holds ? 1 : 0));
            }
            case MONITORENTER, MONITOREXIT -> paths.checkNotNull(s, f.popRef());
            // Comparisons and conversions to integers would let unknown values affect the path.
            default -> throw new UnsupportedFeatureException("floating-point arithmetic");
        }
    }

    // ---- constants, stack and arithmetic --------------------------------------------------------

    private void loadConstant(State s, Frame f, Object constant) {
        if (constant instanceof Integer i) {
            f.pushInt(bits.intConst(i));
        } else if (constant instanceof Long l) {
            f.pushLong(bits.constant(l, Long.SIZE));
        } else if (constant instanceof String) {
            f.push(s.allocate(new Opaque("java/lang/String")));
        } else if (constant instanceof Type) {
            f.push(s.allocate(new Opaque("java/lang/Class")));
        } else if (constant instanceof Float || constant instanceof Double) {
            f.push(UnknownValue.floatingPoint(constant instanceof Double ? 2 : 1));
        } else {
            throw new UnsupportedFeatureException("method handle constants");
        }
    }

    private static void replaceWithFloat(Frame f, int operands, int words) {
        f.popMany(operands);
        f.push(UnknownValue.floatingPoint(words));
    }

    /** Implements the {@code dup} family: copies the top words below the words under them. */
    private static void duplicate(Frame f, int words, int skippedWords) {
        List<Value> top = f.popWords(words);
        List<Value> skipped = skippedWords == 0 ? List.of() : f.popWords(skippedWords);
        f.pushAll(top);
        f.pushAll(skipped);
        f.pushAll(top);
    }

    private BitVecExpr arithmetic(int intOpcode, BitVecExpr a, BitVecExpr b) {
        return switch (intOpcode) {
            case IADD -> bits.add(a, b);
            case ISUB -> bits.sub(a, b);
            case IMUL -> bits.mul(a, b);
            case IAND -> bits.and(a, b);
            case IOR -> bits.or(a, b);
            case IXOR -> bits.xor(a, b);
            case ISHL -> bits.shiftLeft(a, b);
            case ISHR -> bits.shiftRight(a, b);
            case IUSHR -> bits.unsignedShiftRight(a, b);
            default -> throw new IllegalArgumentException("opcode " + intOpcode);
        };
    }

    private boolean checkDivisor(State s, BitVecExpr divisor) {
        BoolExpr zero = bits.equal(divisor, bits.constant(0, divisor.getSortSize()));
        return paths.check(s, zero, "java/lang/ArithmeticException");
    }

    private BitVecExpr narrow(BitVecExpr value, int width, boolean signed) {
        return bits.resize(bits.resize(value, width, signed), Integer.SIZE, signed);
    }

    /** Comparison number {@code kind} in the JVM's order: eq, ne, lt, ge, gt, le. */
    private BoolExpr comparison(int kind, BitVecExpr a, BitVecExpr b) {
        return switch (kind) {
            case 0 -> bits.equal(a, b);
            case 1 -> bits.not(bits.equal(a, b));
            case 2 -> bits.less(a, b);
            case 3 -> bits.lessOrEqual(b, a);
            case 4 -> bits.less(b, a);
            case 5 -> bits.lessOrEqual(a, b);
            default -> throw new IllegalArgumentException("comparison " + kind);
        };
    }

    // ---- control flow ---------------------------------------------------------------------------

    private void jumpIf(State s, AbstractInsnNode insn, BoolExpr condition) {
        paths.branch(s, condition, (state, holds) -> jumpIf(state, insn, holds));
    }

    private void jumpIf(State s, AbstractInsnNode insn, boolean holds) {
        cover(s, holds ? 1 : 0);
        if (holds) {
            s.top().next = s.top().method.indexOf(((JumpInsnNode) insn).label);
        }
    }

    /** Tries the keys one after the other, starting with number {@code from}. */
    private void switchOn(State s, BitVecExpr value, List<Integer> keys, List<LabelNode> labels,
            LabelNode defaultLabel, int from) {
        if (from == keys.size()) {
            cover(s, from);
            s.top().next = s.top().method.indexOf(defaultLabel);
            return;
        }
        // A switch is not a loop: only its last test counts towards the loop bound.
        PathOperations.Continuation continuation = (state, matches) -> {
            if (matches) {
                cover(state, from);
                state.top().next = state.top().method.indexOf(labels.get(from));
            } else {
                switchOn(state, value, keys, labels, defaultLabel, from + 1);
            }
        };
        BoolExpr matches = bits.equal(value, bits.intConst(keys.get(from)));
        if (from == keys.size() - 1) {
            paths.branch(s, matches, continuation);
        } else {
            paths.branchUnbounded(s, matches, continuation);
        }
    }

    private static void cover(State s, int outcome) {
        Frame f = s.top();
        if (f.method.isApplication() && !f.initializer && !f.method.isAssertionSwitch(f.current)) {
            s.lastEdge = new BranchEdge(f.method, f.current, outcome);
            s.edges.add(s.lastEdge);
        }
    }

    private static boolean sameObject(State s, RefValue a, RefValue b) {
        if (!a.equals(b) && !a.isNull() && !b.isNull()
                && LibraryModels.hasUnknownIdentity(s.deref(a))
                && LibraryModels.hasUnknownIdentity(s.deref(b))) {
            throw new UnsupportedFeatureException("identity comparison of strings or boxed numbers");
        }
        return a.equals(b);
    }

    private static void returnFrom(State s, Value value) {
        Frame finished = s.frames.remove(s.frames.size() - 1);
        if (s.frames.isEmpty()) {
            s.outcome = new Returned(value);
        } else if (value != null && !finished.initializer) {
            s.top().push(value);
        }
    }

    // ---- fields ---------------------------------------------------------------------------------

    private ResolvedField resolve(FieldInsnNode insn) {
        return program.resolveField(insn.owner, insn.name).orElseThrow(
                () -> new UnsupportedFeatureException("unknown field " + insn.owner + "." + insn.name));
    }

    private void getStatic(State s, Frame f, FieldInsnNode insn) {
        ResolvedField field = resolve(insn);
        String owner = field.owner().name;
        if (paths.initialize(s, owner)) {
            return;
        }
        Value value = s.statics.get(field.key());
        if (value != null) {
            f.push(value);
        } else if (field.node().value != null) {
            loadConstant(s, f, field.node().value);
        } else if (paths.runsInitializer(owner)) {
            f.push(defaultValue(insn.desc));
        } else {
            f.push(library.staticField(s, field));
        }
    }

    private void putStatic(State s, Frame f, FieldInsnNode insn) {
        ResolvedField field = resolve(insn);
        if (!paths.initialize(s, field.owner().name)) {
            s.statics.put(field.key(), f.pop());
        }
    }

    private void getField(State s, Frame f, FieldInsnNode insn) {
        RefValue ref = f.popRef();
        if (!paths.checkNotNull(s, ref)) {
            return;
        }
        Value value = instance(s, ref).fields().get(resolve(insn).key());
        f.push(value != null ? value : defaultValue(insn.desc));
    }

    private void putField(State s, Frame f, FieldInsnNode insn) {
        Value value = f.pop();
        RefValue ref = f.popRef();
        if (paths.checkNotNull(s, ref)) {
            s.update(ref, instance(s, ref).with(resolve(insn).key(), value));
        }
    }

    private static Instance instance(State s, RefValue ref) {
        if (s.deref(ref) instanceof Instance instance) {
            return instance;
        }
        throw new UnsupportedFeatureException("fields of " + s.deref(ref).type());
    }

    private Value defaultValue(String descriptor) {
        return switch (descriptor.charAt(0)) {
            case 'Z', 'B', 'C', 'S', 'I' -> new IntValue(bits.intConst(0));
            case 'J' -> new LongValue(bits.constant(0, Long.SIZE));
            case 'F' -> UnknownValue.floatingPoint(1);
            case 'D' -> UnknownValue.floatingPoint(2);
            default -> RefValue.NULL;
        };
    }

    // ---- calls ----------------------------------------------------------------------------------

    private void invoke(State s, Frame f, MethodInsnNode insn) {
        int arguments = Type.getArgumentTypes(insn.desc).length;
        String receiverClass = insn.owner;
        if (insn.getOpcode() != INVOKESTATIC) {
            RefValue receiver = f.peekRef(arguments);
            if (!paths.checkNotNull(s, receiver)) {
                return;
            }
            if (insn.getOpcode() != INVOKESPECIAL) {
                receiverClass = s.deref(receiver).type();
            }
            arguments++;
        }
        if (library.invoke(s, f, insn, receiverClass)) {
            return;
        }
        MethodCode callee = program.resolveMethod(receiverClass, insn.name, insn.desc)
                .filter(m -> !m.isAbstract() && !m.isNative() && library.isInterpretable(m))
                .orElseThrow(() -> new UnsupportedFeatureException(
                        "call to " + insn.owner.replace('/', '.') + "." + insn.name));
        if (callee.isStatic() && paths.initialize(s, callee.owner().name)) {
            return;
        }
        if (s.frames.size() >= limits.callDepth()) {
            s.outcome = Abandoned.CALL_DEPTH;
            return;
        }
        enter(s, callee, f.popMany(arguments));
    }

    /** Pushes a frame for the method; for instance methods, the receiver is the first argument. */
    void enter(State s, MethodCode method, List<Value> arguments) {
        Frame callee = new Frame(method, false);
        callee.passArguments(arguments);
        s.frames.add(callee);
        if (method.isApplication()) {
            enteredMethods.add(method);
        }
    }

    // ---- objects and arrays ---------------------------------------------------------------------

    private void newObject(State s, Frame f, String className) {
        if (!paths.initialize(s, className)) {
            f.push(s.allocate(library.isOpaque(className)
                    ? new Opaque(className) : new Instance(className)));
        }
    }

    private static char elementOf(int newArrayOperand) {
        return switch (newArrayOperand) {
            case T_BOOLEAN -> 'Z';
            case T_CHAR -> 'C';
            case T_BYTE -> 'B';
            case T_SHORT -> 'S';
            case T_INT -> 'I';
            case T_LONG -> 'J';
            case T_FLOAT -> 'F';
            case T_DOUBLE -> 'D';
            default -> throw new IllegalArgumentException("array type " + newArrayOperand);
        };
    }

    private void newPrimitiveArray(State s, Frame f, int typeOperand) {
        BoolExpr negative = bits.less(f.peekInt(0), bits.intConst(0));
        if (paths.check(s, negative, NEGATIVE_ARRAY_SIZE)) {
            f.push(s.allocate(emptyArray(elementOf(typeOperand), f.popInt())));
        }
    }

    private HeapObject emptyArray(char element, BitVecExpr length) {
        if (element == 'F' || element == 'D') {
            return new FloatingPointArray("[" + element, length);
        }
        return new PrimitiveArray(
                element, length, bits.zeroArray(PrimitiveArray.elementBits(element)));
    }

    /** Creates an array whose first {@code dimensions} levels are allocated. */
    private void newNestedArray(State s, Frame f, String type, int dimensions) {
        for (int depth = 0; depth < dimensions; depth++) {
            if (!paths.concretize(s, depth)) {
                return;
            }
        }
        for (int depth = dimensions - 1; depth >= 0; depth--) {
            if (!paths.check(s, bits.less(f.peekInt(depth), bits.intConst(0)), NEGATIVE_ARRAY_SIZE)) {
                return;
            }
        }
        int[] lengths = new int[dimensions];
        for (int i = dimensions - 1; i >= 0; i--) {
            lengths[i] = (int) BitVectors.valueOf(f.popInt());
        }
        f.push(allocateNested(s, type, lengths, 0));
    }

    private RefValue allocateNested(State s, String type, int[] lengths, int level) {
        int length = lengths[level];
        String element = type.substring(1);
        if (element.length() == 1) {
            return s.allocate(emptyArray(element.charAt(0), bits.intConst(length)));
        }
        if (length > MAX_REFERENCE_ARRAY) {
            throw new UnsupportedFeatureException("very large arrays of references");
        }
        List<Value> elements = new ArrayList<>(length);
        for (int i = 0; i < length; i++) {
            elements.add(level + 1 < lengths.length
                    ? allocateNested(s, element, lengths, level + 1)
                    : RefValue.NULL);
        }
        return s.allocate(new ReferenceArray(type, elements));
    }

    private void loadElement(State s, Frame f) {
        RefValue ref = f.peekRef(1);
        if (!checkAccess(s, f, ref, 0)) {
            return;
        }
        HeapObject array = s.deref(ref);
        if (array instanceof PrimitiveArray primitive) {
            if (!paths.resolveIndex(s, 0)) {
                return;
            }
            BitVecExpr element =
                    paths.define(s, bits.select(primitive.contents(), f.peekInt(0)));
            if (element == null) {
                return;
            }
            f.popMany(2);
            if (primitive.element() == 'J') {
                f.pushLong(element);
            } else {
                f.pushInt(bits.resize(element, Integer.SIZE, primitive.element() != 'C'));
            }
        } else if (array instanceof FloatingPointArray floating) {
            f.popMany(2);
            f.push(UnknownValue.floatingPoint(floating.elementWords()));
        } else if (paths.concretize(s, 0)) {
            int index = (int) BitVectors.valueOf(f.popInt());
            f.popRef();
            f.push(((ReferenceArray) array).elements().get(index));
        }
    }

    private void storeElement(State s, Frame f) {
        RefValue ref = f.peekRef(2);
        if (!checkAccess(s, f, ref, 1)) {
            return;
        }
        HeapObject array = s.deref(ref);
        if (array instanceof PrimitiveArray primitive) {
            if (!paths.resolveIndex(s, 1)) {
                return;
            }
            BitVecExpr value = primitive.element() == 'J' ? f.popLong() : f.popInt();
            BitVecExpr element =
                    bits.resize(value, PrimitiveArray.elementBits(primitive.element()), true);
            BitVecExpr index = f.popInt();
            f.popRef();
            s.update(ref, primitive.withContents(bits.store(primitive.contents(), index, element)));
        } else if (array instanceof FloatingPointArray) {
            f.popMany(3);
        } else if (paths.concretize(s, 1)) {
            ReferenceArray references = (ReferenceArray) array;
            Value value = f.pop();
            int index = (int) BitVectors.valueOf(f.popInt());
            f.popRef();
            if (value instanceof RefValue element && !element.isNull() && !program.isSubtype(
                    "[" + descriptor(s.deref(element).type()), references.type())) {
                paths.raise(s, "java/lang/ArrayStoreException");
            } else {
                s.update(ref, references.with(index, value));
            }
        }
    }

    private static String descriptor(String type) {
        return type.startsWith("[") ? type : "L" + type + ";";
    }

    /** Null and bounds check for the array access whose index is at the given stack depth. */
    private boolean checkAccess(State s, Frame f, RefValue ref, int indexDepth) {
        return paths.checkNotNull(s, ref)
                && paths.checkIndex(s, f.peekInt(indexDepth), library.lengthOf(s.deref(ref)));
    }
}
