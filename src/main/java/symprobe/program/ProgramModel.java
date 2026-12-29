package symprobe.program;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * Bytecode of the analysed application plus, on demand, of the running JDK.
 *
 * <p>All class names are JVM internal names ({@code java/lang/Object}); array types are written as
 * descriptors ({@code [I}).
 */
public final class ProgramModel {

    private static final String OBJECT = "java/lang/Object";

    private final Map<String, ClassNode> application = new TreeMap<>();
    private final Map<String, Optional<ClassNode>> library = new HashMap<>();
    private final Map<MethodNode, MethodCode> codeCache = new HashMap<>();

    private ProgramModel() {}

    /** Reads every class found in the given class directories and jar files. */
    public static ProgramModel load(List<Path> classPath) throws IOException {
        ProgramModel model = new ProgramModel();
        for (Path entry : classPath) {
            if (Files.isDirectory(entry)) {
                model.readTree(entry);
            } else {
                try (FileSystem jar = FileSystems.newFileSystem(entry)) {
                    model.readTree(jar.getPath("/"));
                }
            }
        }
        return model;
    }

    private void readTree(Path root) throws IOException {
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : (Iterable<Path>) files::iterator) {
                String name = file.toString();
                if (name.endsWith(".class") && !name.endsWith("module-info.class")
                        && !name.startsWith("/META-INF/")) {
                    ClassNode node = parse(Files.readAllBytes(file));
                    application.put(node.name, node);
                }
            }
        }
    }

    private static ClassNode parse(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, ClassReader.SKIP_FRAMES);
        return node;
    }

    public Collection<ClassNode> applicationClasses() {
        return application.values();
    }

    public boolean isApplication(String className) {
        return application.containsKey(className);
    }

    /** Finds a class in the application, falling back to the JDK. */
    public Optional<ClassNode> find(String className) {
        ClassNode node = application.get(className);
        return node != null
                ? Optional.of(node)
                : library.computeIfAbsent(className, ProgramModel::readLibraryClass);
    }

    private static Optional<ClassNode> readLibraryClass(String className) {
        try (InputStream in = ClassLoader.getSystemResourceAsStream(className + ".class")) {
            return in == null ? Optional.empty() : Optional.of(parse(in.readAllBytes()));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Resolves a method starting at {@code className}: first the class and its superclasses, then
     * default methods of all superinterfaces.
     */
    public Optional<MethodCode> resolveMethod(String className, String name, String descriptor) {
        for (ClassNode c = find(className).orElse(null); c != null; c = superClass(c)) {
            for (MethodNode m : c.methods) {
                if (m.name.equals(name) && m.desc.equals(descriptor)) {
                    return Optional.of(code(c, m));
                }
            }
        }
        for (ClassNode c = find(className).orElse(null); c != null; c = superClass(c)) {
            for (String itf : c.interfaces) {
                Optional<MethodCode> inherited = resolveMethod(itf, name, descriptor)
                        .filter(m -> !m.isAbstract());
                if (inherited.isPresent()) {
                    return inherited;
                }
            }
        }
        return Optional.empty();
    }

    /** The unique wrapper of a method body, so that it can be used as an identity. */
    public MethodCode code(ClassNode owner, MethodNode method) {
        return codeCache.computeIfAbsent(
                method, m -> new MethodCode(owner, m, isApplication(owner.name)));
    }

    /** Finds the class or interface that really declares a field referenced through a subclass. */
    public Optional<ResolvedField> resolveField(String className, String name) {
        ClassNode c = find(className).orElse(null);
        if (c == null) {
            return Optional.empty();
        }
        for (FieldNode f : c.fields) {
            if (f.name.equals(name)) {
                return Optional.of(new ResolvedField(c, f));
            }
        }
        for (String itf : c.interfaces) {
            Optional<ResolvedField> field = resolveField(itf, name);
            if (field.isPresent()) {
                return field;
            }
        }
        return c.superName == null ? Optional.empty() : resolveField(c.superName, name);
    }

    /** Whether a value of type {@code sub} may be assigned to a variable of type {@code sup}. */
    public boolean isSubtype(String sub, String sup) {
        if (sub.equals(sup) || sup.equals(OBJECT)) {
            return true;
        }
        if (sub.startsWith("[")) {
            if (!sup.startsWith("[")) {
                return sup.equals("java/lang/Cloneable") || sup.equals("java/io/Serializable");
            }
            String subElement = sub.substring(1);
            String supElement = sup.substring(1);
            return isReference(subElement) && isReference(supElement)
                    && isSubtype(stripDescriptor(subElement), stripDescriptor(supElement));
        }
        ClassNode c = find(sub).orElse(null);
        if (c == null) {
            return false;
        }
        return c.interfaces.stream().anyMatch(itf -> isSubtype(itf, sup))
                || (c.superName != null && isSubtype(c.superName, sup));
    }

    private static boolean isReference(String descriptor) {
        return descriptor.startsWith("L") || descriptor.startsWith("[");
    }

    private static String stripDescriptor(String descriptor) {
        return descriptor.startsWith("L")
                ? descriptor.substring(1, descriptor.length() - 1)
                : descriptor;
    }

    /** The superclass, or null for {@code Object} and for unknown classes. */
    public ClassNode superClass(ClassNode c) {
        return c.superName == null ? null : find(c.superName).orElse(null);
    }

    /** A field together with the class that declares it. */
    public record ResolvedField(ClassNode owner, FieldNode node) {

        public boolean isStatic() {
            return (node.access & Opcodes.ACC_STATIC) != 0;
        }

        /** A key that is unique across the program. */
        public String key() {
            return owner.name + "." + node.name;
        }
    }
}
