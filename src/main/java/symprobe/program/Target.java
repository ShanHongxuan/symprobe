package symprobe.program;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import org.objectweb.asm.tree.ClassNode;

/**
 * What the user asked to analyse. Java sources are compiled to a temporary directory; class
 * directories and jar files are used as they are.
 */
public final class Target implements AutoCloseable {

    private final List<Path> classPath;
    private final List<Path> sources;
    private final Path compiled;
    private final ProgramModel program;

    private Target(List<Path> classPath, List<Path> sources, Path compiled) throws IOException {
        this.classPath = List.copyOf(classPath);
        this.sources = List.copyOf(sources);
        this.compiled = compiled;
        this.program = ProgramModel.load(classPath);
    }

    /**
     * Opens the inputs.
     *
     * @param inputs {@code .java} files, jar files, or directories holding sources or classes
     * @throws InputException if an input is missing or does not compile
     */
    public static Target open(List<Path> inputs) throws IOException, InputException {
        List<Path> sources = new ArrayList<>();
        List<Path> classPath = new ArrayList<>();
        for (Path input : inputs) {
            if (!Files.exists(input)) {
                throw new InputException("no such file or directory: " + input);
            } else if (Files.isDirectory(input)) {
                List<Path> found = javaFiles(input);
                sources.addAll(found);
                if (found.isEmpty()) {
                    classPath.add(input);
                }
            } else if (input.toString().endsWith(".java")) {
                sources.add(input);
            } else if (input.toString().endsWith(".jar")) {
                classPath.add(input);
            } else {
                throw new InputException("expected a .java file, a .jar file or a directory: " + input);
            }
        }
        if (sources.isEmpty()) {
            return new Target(classPath, sources, null);
        }
        Path output = Files.createTempDirectory("symprobe-classes");
        try {
            compile(sources, classPath, output);
            classPath.add(0, output);
            return new Target(classPath, sources, output);
        } catch (IOException | InputException | RuntimeException e) {
            deleteTree(output);
            throw e;
        }
    }

    private static List<Path> javaFiles(Path directory) throws IOException {
        try (Stream<Path> files = Files.walk(directory)) {
            return files.filter(f -> f.toString().endsWith(".java")).sorted().toList();
        }
    }

    private static void compile(List<Path> sources, List<Path> classPath, Path output)
            throws IOException, InputException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new InputException("analysing .java files needs a JDK, but only a JRE was found");
        }
        List<String> options = List.of("-g", "-nowarn", "-proc:none", "-encoding", "UTF-8",
                "-d", output.toString(),
                "-cp", String.join(java.io.File.pathSeparator,
                        classPath.stream().map(Path::toString).toList()));
        StringWriter messages = new StringWriter();
        try (StandardJavaFileManager files = compiler.getStandardFileManager(null, null, null)) {
            boolean success = compiler.getTask(messages, files, null, options, null,
                    files.getJavaFileObjectsFromPaths(sources)).call();
            if (!success) {
                throw new InputException("compilation failed:\n" + messages);
            }
        }
    }

    public List<Path> classPath() {
        return classPath;
    }

    public ProgramModel program() {
        return program;
    }

    /** The source file a class was compiled from, if it was given as input. */
    public Optional<Path> sourceOf(ClassNode c) {
        if (c.sourceFile == null) {
            return Optional.empty();
        }
        int slash = c.name.lastIndexOf('/');
        Path expected = Path.of(c.name.substring(0, slash + 1) + c.sourceFile);
        return sources.stream().filter(s -> s.endsWith(expected)).findFirst()
                .or(() -> sources.stream().filter(s -> s.endsWith(c.sourceFile)).findFirst());
    }

    @Override
    public void close() throws IOException {
        if (compiled != null) {
            deleteTree(compiled);
        }
    }

    private static void deleteTree(Path root) throws IOException {
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(file);
            }
        }
    }

    /** The user supplied something that cannot be analysed. */
    public static final class InputException extends Exception {
        private static final long serialVersionUID = 1L;

        InputException(String message) {
            super(message);
        }
    }
}
