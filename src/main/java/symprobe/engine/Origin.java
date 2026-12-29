package symprobe.engine;

/**
 * Where an exception was created, seen from the application.
 *
 * @param className internal name of the innermost application class on the call stack
 * @param method name of the innermost application method
 * @param line source line, or -1 if unknown
 * @param implicit true if the JVM or a JDK method raised the exception, false if the application
 *     created it itself
 */
public record Origin(String className, String method, int line, boolean implicit) {

    @Override
    public String toString() {
        return className.replace('/', '.') + "." + method + (line > 0 ? ":" + line : "");
    }
}
