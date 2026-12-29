package symprobe.replay;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.objectweb.asm.Type;

/**
 * Runs methods of the analysed program in a separate JVM. Reads one JSON request per line from
 * standard input and answers with one line on standard output.
 *
 * <p>Every request gets a new class loader, so static fields start from scratch as they do in the
 * symbolic execution.
 */
final class ReplayWorker {

    private final URL[] classPath;

    private ReplayWorker(URL[] classPath) {
        this.classPath = classPath;
    }

    public static void main(String[] args) throws IOException {
        URL[] classPath = new URL[args.length];
        for (int i = 0; i < args.length; i++) {
            classPath[i] = Path.of(args[i]).toUri().toURL();
        }
        PrintStream answers = new PrintStream(System.out, true, StandardCharsets.UTF_8);
        // Output of the analysed program must not be mistaken for an answer.
        System.setOut(new PrintStream(OutputStream.nullOutputStream()));
        System.setErr(new PrintStream(OutputStream.nullOutputStream()));

        ReplayWorker worker = new ReplayWorker(classPath);
        BufferedReader requests =
                new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        for (String line; (line = requests.readLine()) != null; ) {
            answers.println(worker.run(JsonParser.parseString(line).getAsJsonObject()));
        }
    }

    private JsonObject run(JsonObject request) {
        JsonObject answer = new JsonObject();
        try (URLClassLoader loader =
                new URLClassLoader(classPath, ClassLoader.getPlatformClassLoader())) {
            loader.setDefaultAssertionStatus(true);
            Method method = findMethod(loader, request);
            try {
                Object result = method.invoke(receiver(method), arguments(request, method));
                answer.addProperty("kind", "returned");
                Type type = Type.getType(method.getReturnType());
                if (result == null || ValueCodec.supports(type)) {
                    answer.add("value", ValueCodec.encode(result));
                }
            } catch (InvocationTargetException e) {
                describe(answer, e.getCause(), loader);
            }
        } catch (ReflectiveOperationException | IOException | LinkageError e) {
            answer.addProperty("kind", "error");
            answer.addProperty("message", e.toString());
        }
        return answer;
    }

    private static Method findMethod(ClassLoader loader, JsonObject request)
            throws ReflectiveOperationException {
        String name = request.get("method").getAsString();
        String descriptor = request.get("descriptor").getAsString();
        Class<?> owner = Class.forName(request.get("class").getAsString(), false, loader);
        for (Method method : owner.getDeclaredMethods()) {
            if (method.getName().equals(name)
                    && Type.getMethodDescriptor(method).equals(descriptor)) {
                method.setAccessible(true);
                return method;
            }
        }
        throw new NoSuchMethodException(name + descriptor);
    }

    private static Object receiver(Method method) throws ReflectiveOperationException {
        if (Modifier.isStatic(method.getModifiers())) {
            return null;
        }
        Constructor<?> constructor = method.getDeclaringClass().getDeclaredConstructor();
        constructor.setAccessible(true);
        return constructor.newInstance();
    }

    private static Object[] arguments(JsonObject request, Method method) {
        Type[] types = Type.getArgumentTypes(method);
        JsonArray encoded = request.getAsJsonArray("arguments");
        Object[] arguments = new Object[types.length];
        for (int i = 0; i < types.length; i++) {
            arguments[i] = ValueCodec.decode(encoded.get(i), types[i]);
        }
        return arguments;
    }

    /** Reports the exception and the innermost stack frame that belongs to the program. */
    private static void describe(JsonObject answer, Throwable exception, ClassLoader loader) {
        answer.addProperty("kind", "threw");
        answer.addProperty("exception", exception.getClass().getName());
        for (StackTraceElement frame : exception.getStackTrace()) {
            if (isApplicationClass(frame.getClassName(), loader)) {
                answer.addProperty("line", frame.getLineNumber());
                return;
            }
        }
    }

    private static boolean isApplicationClass(String name, ClassLoader loader) {
        try {
            return Class.forName(name, false, loader).getClassLoader() == loader;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }
}
