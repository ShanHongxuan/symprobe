package symprobe.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import symprobe.program.MethodCode;
import symprobe.program.ProgramModel;

/**
 * A method that can be explored on its own.
 *
 * @param method the method under test
 * @param constructor no-argument constructor that creates the receiver, or null if static
 */
public record EntryPoint(MethodCode method, MethodCode constructor) {

    private static final String SCALARS = "ZBCSIJ";

    /** A method that was not analysed, and why. */
    public record Skipped(String method, String reason) {}

    /** All methods of a program, divided into those that can be explored and the others. */
    public record Selection(List<EntryPoint> entryPoints, List<Skipped> skipped) {}

    /**
     * Collects the non-private methods of the application.
     *
     * @param filter {@code Class} or {@code Class#method} (simple or qualified class name), or null
     *     for everything
     */
    public static Selection select(ProgramModel program, String filter) {
        List<EntryPoint> entryPoints = new ArrayList<>();
        List<Skipped> skipped = new ArrayList<>();
        for (ClassNode c : program.applicationClasses()) {
            for (MethodNode m : c.methods) {
                boolean relevant = !m.name.startsWith("<")
                        && (m.access & (Opcodes.ACC_PRIVATE | Opcodes.ACC_SYNTHETIC
                                | Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) == 0
                        && !isGeneratedForEnum(c, m)
                        && !(m.name.equals("main") && m.desc.equals("([Ljava/lang/String;)V"));
                if (!relevant || !matches(filter, c, m)) {
                    continue;
                }
                MethodCode method = program.code(c, m);
                Optional<MethodCode> constructor = noArgumentConstructor(program, c);
                String unsupported = unsupportedParameter(m);
                if (unsupported != null) {
                    skipped.add(new Skipped(method.toString(), "parameter type " + unsupported));
                } else if (method.isStatic()) {
                    entryPoints.add(new EntryPoint(method, null));
                } else if (constructor.isPresent()) {
                    entryPoints.add(new EntryPoint(method, constructor.get()));
                } else {
                    skipped.add(new Skipped(method.toString(), "no accessible no-argument constructor"));
                }
            }
        }
        return new Selection(entryPoints, skipped);
    }

    private static boolean isGeneratedForEnum(ClassNode c, MethodNode m) {
        return "java/lang/Enum".equals(c.superName)
                && (m.name.equals("values") && m.desc.startsWith("()")
                        || m.name.equals("valueOf") && m.desc.startsWith("(Ljava/lang/String;)"));
    }

    private static boolean matches(String filter, ClassNode c, MethodNode m) {
        if (filter == null) {
            return true;
        }
        int hash = filter.indexOf('#');
        String className = hash < 0 ? filter : filter.substring(0, hash);
        String qualified = c.name.replace('/', '.').replace('$', '.');
        String wanted = className.replace('$', '.');
        return (qualified.equals(wanted) || qualified.endsWith("." + wanted))
                && (hash < 0 || m.name.equals(filter.substring(hash + 1)));
    }

    private static Optional<MethodCode> noArgumentConstructor(ProgramModel program, ClassNode c) {
        if ((c.access & Opcodes.ACC_ABSTRACT) != 0) {
            return Optional.empty();
        }
        return c.methods.stream()
                .filter(m -> m.name.equals("<init>") && m.desc.equals("()V")
                        && (m.access & Opcodes.ACC_PRIVATE) == 0)
                .findFirst()
                .map(m -> program.code(c, m));
    }

    private static String unsupportedParameter(MethodNode m) {
        for (Type type : Type.getArgumentTypes(m.desc)) {
            String descriptor = type.getDescriptor();
            String scalar = descriptor.startsWith("[") ? descriptor.substring(1) : descriptor;
            if (scalar.length() != 1 || !SCALARS.contains(scalar)) {
                return type.getClassName();
            }
        }
        return null;
    }

    public List<Type> parameterTypes() {
        return List.of(Type.getArgumentTypes(method.node().desc));
    }

    public Type returnType() {
        return Type.getReturnType(method.node().desc);
    }

    /** Readable signature such as {@code Shapes.area(int, int[])}. */
    public String signature() {
        List<String> types = parameterTypes().stream().map(Type::getClassName).toList();
        return method.owner().name.replace('/', '.') + "." + method.node().name
                + "(" + String.join(", ", types) + ")";
    }
}
