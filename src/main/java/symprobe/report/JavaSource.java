package symprobe.report;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.List;
import symprobe.engine.EntryPoint;
import symprobe.engine.PathCase;

/** Renders names and values as Java source code. */
final class JavaSource {

    private JavaSource() {}

    /** An expression of exactly the type of the given value. */
    static String expression(Object value) {
        if (value == null) {
            return "null";
        } else if (value instanceof Byte || value instanceof Short) {
            return "(" + (value instanceof Byte ? "byte" : "short") + ") " + value;
        } else if (value.getClass().isArray()) {
            return "new " + value.getClass().getComponentType() + "[] " + arrayInitializer(value);
        }
        return element(value);
    }

    private static String arrayInitializer(Object array) {
        List<String> elements = new ArrayList<>();
        for (int i = 0; i < Array.getLength(array); i++) {
            elements.add(element(Array.get(array, i)));
        }
        return "{" + String.join(", ", elements) + "}";
    }

    private static String element(Object value) {
        if (value instanceof Long) {
            return value + "L";
        } else if (value instanceof Character c) {
            boolean printable = c >= ' ' && c <= '~' && c != '\'' && c != '\\';
            return printable ? "'" + c + "'" : "(char) " + (int) c;
        }
        return value.toString();
    }

    /** Arguments of a call, separated by commas. */
    static String arguments(PathCase testCase) {
        return String.join(", ", testCase.arguments().stream().map(JavaSource::expression).toList());
    }

    /** The call that a test case stands for. */
    static String call(EntryPoint entry, PathCase testCase) {
        String owner = simpleName(entry.method().owner().name);
        return (entry.method().isStatic() ? owner : "new " + owner + "()")
                + "." + entry.method().node().name + "(" + arguments(testCase) + ")";
    }

    /** Class name without package; nested classes are written as {@code Outer.Inner}. */
    static String simpleName(String internalName) {
        return internalName.substring(internalName.lastIndexOf('/') + 1).replace('$', '.');
    }

    static String packageName(String internalName) {
        int slash = internalName.lastIndexOf('/');
        return slash < 0 ? "" : internalName.substring(0, slash).replace('/', '.');
    }
}
