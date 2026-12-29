package symprobe.engine;

import com.microsoft.z3.ArrayExpr;
import com.microsoft.z3.BitVecExpr;
import com.microsoft.z3.BitVecSort;
import com.microsoft.z3.BoolExpr;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import symprobe.engine.HeapObject.FloatingPointArray;
import symprobe.engine.HeapObject.Instance;
import symprobe.engine.HeapObject.Opaque;
import symprobe.engine.HeapObject.PrimitiveArray;
import symprobe.engine.HeapObject.ReferenceArray;
import symprobe.engine.Value.IntValue;
import symprobe.engine.Value.RefValue;
import symprobe.engine.Value.UnknownValue;
import symprobe.program.MethodCode;
import symprobe.program.ProgramModel;
import symprobe.program.ProgramModel.ResolvedField;
import symprobe.solver.BitVectors;

/**
 * Decides how calls into the JDK are treated.
 *
 * <p>Pure Java code of {@code java.util} and of a few {@code java.lang} classes is interpreted like
 * application code. Native methods and strings get a hand-written model here. Anything else is
 * unsupported.
 */
final class LibraryModels {

    private static final String STRING = "java/lang/String";
    private static final String THROWABLE = "java/lang/Throwable";
    private static final String PRINT_STREAM = "java/io/PrintStream";
    private static final Set<String> STRING_BUILDERS =
            Set.of("java/lang/StringBuilder", "java/lang/StringBuffer");
    private static final Set<String> BOXES = Set.of("java/lang/Integer", "java/lang/Long",
            "java/lang/Short", "java/lang/Byte", "java/lang/Character", "java/lang/Boolean");
    private static final Set<String> INTERPRETED = Set.of("java/lang/Object", "java/lang/Math",
            "java/lang/StrictMath", "java/lang/Number", "java/lang/Enum", "java/lang/Record",
            "java/lang/Iterable", "jdk/internal/util/ArraysSupport");
    /** Longest range that {@code System.arraycopy} copies element by element. */
    private static final int MAX_COPY = 10_000;

    private final ProgramModel program;
    private final BitVectors bits;
    private final PathOperations paths;

    LibraryModels(ProgramModel program, BitVectors bits, PathOperations paths) {
        this.program = program;
        this.bits = bits;
        this.paths = paths;
    }

    /** Whether the bytecode of a method may be executed symbolically. */
    boolean isInterpretable(MethodCode method) {
        String owner = method.owner().name;
        return method.isApplication() || owner.startsWith("java/util/")
                || INTERPRETED.contains(owner) || BOXES.contains(owner);
    }

    /** Whether instances of the class are represented without contents. */
    boolean isOpaque(String className) {
        return STRING_BUILDERS.contains(className);
    }

    /**
     * Whether two references to such objects may denote the same object in reality although they are
     * different here, because the JVM caches boxed numbers and interns strings.
     */
    static boolean hasUnknownIdentity(HeapObject object) {
        return object instanceof Opaque || BOXES.contains(object.type());
    }

    /** Value of a static field in a class whose initializer is not interpreted. */
    Value staticField(State s, ResolvedField field) {
        if (field.node().desc.equals("L" + PRINT_STREAM + ";")) {
            RefValue stream = s.allocate(new Opaque(PRINT_STREAM));
            s.statics.put(field.key(), stream);
            return stream;
        }
        if (field.owner().name.equals("java/lang/Boolean") && !field.node().name.equals("TYPE")) {
            BitVecExpr content = bits.intConst(field.node().name.equals("TRUE") ? 1 : 0);
            RefValue box = s.allocate(new Instance("java/lang/Boolean",
                    Map.of("java/lang/Boolean.value", new IntValue(content))));
            s.statics.put(field.key(), box);
            return box;
        }
        String reason = "static field " + field.key().replace('/', '.');
        String descriptor = field.node().desc;
        int words = descriptor.equals("J") || descriptor.equals("D") ? 2 : 1;
        return new UnknownValue(words, descriptor.length() > 1, reason);
    }

    /** Models string concatenation; lambdas can be created but not called. */
    void invokeDynamic(State s, Frame f, InvokeDynamicInsnNode insn) {
        if (!insn.bsm.getOwner().equals("java/lang/invoke/StringConcatFactory")) {
            if (insn.bsm.getOwner().equals("java/lang/invoke/LambdaMetafactory")) {
                f.popMany(Type.getArgumentTypes(insn.desc).length);
                f.push(UnknownValue.reference("lambdas and method references"));
                return;
            }
            throw new UnsupportedFeatureException("generated record methods");
        }
        rejectCustomToString(s, f.popMany(Type.getArgumentTypes(insn.desc).length));
        f.push(s.allocate(new Opaque(STRING)));
    }

    /**
     * Executes a call if there is a model for it.
     *
     * @param receiverClass runtime class of the receiver, or the static owner if there is none
     * @return false if the call must be handled by interpreting the callee
     */
    boolean invoke(State s, Frame f, MethodInsnNode insn, String receiverClass) {
        int parameters = Type.getArgumentTypes(insn.desc).length;
        if (insn.name.equals("clone") && receiverClass.startsWith("[")) {
            f.push(s.allocate(s.deref(f.popRef()))); // heap objects are immutable
            return true;
        } else if (insn.name.equals("<init>") && !program.isApplication(receiverClass)
                && program.isSubtype(receiverClass, THROWABLE)) {
            RefValue exception = f.peekRef(parameters);
            f.popMany(parameters + 1);
            paths.recordOrigin(s, exception);
            return true;
        } else if (insn.name.equals("printStackTrace")
                && program.isSubtype(receiverClass, THROWABLE)) {
            f.popMany(parameters + 1);
            return true;
        } else if (receiverClass.equals(PRINT_STREAM) || STRING_BUILDERS.contains(receiverClass)) {
            return invokeOnText(s, f, insn, parameters);
        } else if (insn.getOpcode() != Opcodes.INVOKESTATIC) {
            return invokeClassQuery(f, insn, receiverClass);
        }
        return invokeStatic(s, f, insn, parameters);
    }

    /** Output and string building have no effect on the analysis except for their result. */
    private static boolean invokeOnText(State s, Frame f, MethodInsnNode insn, int parameters) {
        Type result = Type.getReturnType(insn.desc);
        boolean returnsReceiver = result.getInternalName().equals(insn.owner);
        boolean returnsString = result.getInternalName().equals(STRING);
        if (result != Type.VOID_TYPE && !returnsReceiver && !returnsString) {
            return false;
        }
        RefValue receiver = f.peekRef(parameters);
        rejectCustomToString(s, f.popMany(parameters));
        f.popRef();
        if (returnsReceiver) {
            f.push(receiver);
        } else if (returnsString) {
            f.push(s.allocate(new Opaque(STRING)));
        }
        return true;
    }

    /** Converting an object to a string would run code that is not visible to the analysis. */
    private static void rejectCustomToString(State s, List<Value> arguments) {
        for (Value argument : arguments) {
            boolean unknown = argument instanceof UnknownValue u && u.isReference();
            if (unknown || argument instanceof RefValue ref && !ref.isNull()
                    && !hasUnknownIdentity(s.deref(ref))) {
                throw new UnsupportedFeatureException("string conversion of objects");
            }
        }
    }

    private boolean invokeClassQuery(Frame f, MethodInsnNode insn, String receiverClass) {
        if (receiverClass.equals("java/lang/Class") && insn.name.equals("desiredAssertionStatus")) {
            f.popRef();
            f.pushInt(bits.intConst(1)); // assertions are always enabled
            return true;
        }
        return false;
    }

    private boolean invokeStatic(State s, Frame f, MethodInsnNode insn, int parameters) {
        switch (insn.owner + "." + insn.name) {
            case "java/lang/System.arraycopy" -> arrayCopy(s, f);
            case "java/lang/reflect/Array.getLength" -> {
                RefValue array = f.peekRef(0);
                if (!paths.checkNotNull(s, array)) {
                    return true;
                } else if (!s.deref(array).type().startsWith("[")) {
                    return false;
                }
                f.popRef();
                f.pushInt(lengthOf(s.deref(array)));
            }
            case "java/util/Objects.checkIndex", "jdk/internal/util/Preconditions.checkIndex" -> {
                if (!insn.desc.startsWith("(II")) {
                    return false;
                }
                checkIndex(s, f, parameters);
            }
            case "java/util/Arrays.copyOf" -> {
                if (!insn.desc.startsWith("([Ljava/lang/Object;I)")) {
                    return false;
                }
                copyReferences(s, f);
            }
            default -> {
                Type result = Type.getReturnType(insn.desc);
                if (insn.owner.equals("java/lang/Math")
                        && (result == Type.DOUBLE_TYPE || result == Type.FLOAT_TYPE)) {
                    f.popMany(parameters);
                    f.push(UnknownValue.floatingPoint(result.getSize()));
                    return true;
                } else if (parameters != 1) {
                    return false;
                }
                boolean primitive = Type.getArgumentTypes(insn.desc)[0].getSort() < Type.ARRAY;
                boolean toText = result.getInternalName().equals(STRING);
                if (primitive && BOXES.contains(insn.owner) && insn.name.equals("valueOf")) {
                    f.push(s.allocate(
                            new Instance(insn.owner, Map.of(insn.owner + ".value", f.pop()))));
                } else if (toText && (primitive && BOXES.contains(insn.owner)
                        || insn.owner.equals(STRING) && !insn.desc.startsWith("([C"))) {
                    rejectCustomToString(s, f.popMany(1));
                    f.push(s.allocate(new Opaque(STRING)));
                } else {
                    return false;
                }
            }
        }
        return true;
    }

    private void checkIndex(State s, Frame f, int parameters) {
        BitVecExpr index = f.peekInt(parameters - 1);
        BitVecExpr length = f.peekInt(parameters - 2);
        BoolExpr outside =
                bits.or(bits.less(index, bits.intConst(0)), bits.lessOrEqual(length, index));
        if (paths.check(s, outside, "java/lang/IndexOutOfBoundsException")) {
            f.popMany(parameters);
            f.pushInt(index);
        }
    }

    private void copyReferences(State s, Frame f) {
        RefValue source = f.peekRef(1);
        if (!paths.concretize(s, 0)
                || !paths.check(s, bits.less(f.peekInt(0), bits.intConst(0)),
                        "java/lang/NegativeArraySizeException")
                || !paths.checkNotNull(s, source)) {
            return;
        }
        int length = (int) BitVectors.valueOf(f.popInt());
        f.popRef();
        if (length > MAX_COPY) {
            throw new UnsupportedFeatureException("very large arrays of references");
        }
        ReferenceArray original = (ReferenceArray) s.deref(source);
        List<Value> elements = new ArrayList<>(length);
        for (int i = 0; i < length; i++) {
            elements.add(i < original.elements().size() ? original.elements().get(i) : RefValue.NULL);
        }
        f.push(s.allocate(new ReferenceArray(original.type(), elements)));
    }

    /** {@code System.arraycopy(source, sourceStart, target, targetStart, count)}. */
    private void arrayCopy(State s, Frame f) {
        RefValue source = f.peekRef(4);
        RefValue target = f.peekRef(2);
        if (!paths.checkNotNull(s, source) || !paths.checkNotNull(s, target)) {
            return;
        }
        HeapObject from = s.deref(source);
        HeapObject to = s.deref(target);
        BoolExpr outside = bits.or(
                outsideRange(f.peekInt(3), f.peekInt(0), lengthOf(from)),
                outsideRange(f.peekInt(1), f.peekInt(0), lengthOf(to)));
        if (!paths.check(s, outside, "java/lang/ArrayIndexOutOfBoundsException")
                || !paths.concretize(s, 0)) {
            return;
        }
        int count = (int) BitVectors.valueOf(f.peekInt(0));
        if (count > MAX_COPY) {
            throw new UnsupportedFeatureException("copying very large arrays");
        }
        if (from instanceof PrimitiveArray source1 && to instanceof PrimitiveArray target1
                && source1.element() == target1.element()) {
            ArrayExpr<BitVecSort, BitVecSort> contents = target1.contents();
            for (int i = 0; i < count; i++) {
                BitVecExpr offset = bits.intConst(i);
                contents = bits.store(contents, bits.add(f.peekInt(1), offset),
                        bits.select(source1.contents(), bits.add(f.peekInt(3), offset)));
            }
            s.update(target, target1.withContents(contents));
        } else if (from instanceof ReferenceArray source1 && to instanceof ReferenceArray target1
                && program.isSubtype(source1.type(), target1.type())) {
            if (!paths.concretize(s, 1) || !paths.concretize(s, 3)) {
                return;
            }
            int targetStart = (int) BitVectors.valueOf(f.peekInt(1));
            int sourceStart = (int) BitVectors.valueOf(f.peekInt(3));
            List<Value> elements = new ArrayList<>(target1.elements());
            for (int i = 0; i < count; i++) {
                elements.set(targetStart + i, source1.elements().get(sourceStart + i));
            }
            s.update(target, new ReferenceArray(target1.type(), elements));
        } else if (!(from instanceof FloatingPointArray) || !from.type().equals(to.type())) {
            throw new UnsupportedFeatureException("copying between different array types");
        }
        f.popMany(5);
    }

    /** The length of an array of any kind. */
    BitVecExpr lengthOf(HeapObject array) {
        if (array instanceof PrimitiveArray primitive) {
            return primitive.length();
        } else if (array instanceof FloatingPointArray floating) {
            return floating.length();
        }
        return bits.intConst(((ReferenceArray) array).elements().size());
    }

    /** Whether {@code start .. start + count - 1} is not a valid range; immune to overflow. */
    private BoolExpr outsideRange(BitVecExpr start, BitVecExpr count, BitVecExpr length) {
        BitVecExpr zero = bits.intConst(0);
        BitVecExpr end = bits.add(
                bits.resize(start, Long.SIZE, true), bits.resize(count, Long.SIZE, true));
        return bits.or(bits.less(start, zero), bits.less(count, zero),
                bits.less(bits.resize(length, Long.SIZE, true), end));
    }
}
