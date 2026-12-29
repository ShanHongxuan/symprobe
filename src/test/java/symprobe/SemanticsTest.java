package symprobe;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import symprobe.report.MethodReport;

/**
 * Differential tests: whatever the engine predicts must happen on the real JVM. Each method below
 * exercises a group of instructions; the replay compares return values, exceptions and lines.
 */
class SemanticsTest {

    @TempDir
    Path directory;

    /** All paths must be explored and all predictions must be right. */
    private void assertFaithful(String body) {
        List<MethodReport> reports = Programs.analyse(directory, body);
        assertFalse(reports.isEmpty());
        assertAll(reports.stream().map(report -> () -> {
            assertEquals(List.of(), report.unconfirmed(), report.entry().signature());
            assertTrue(report.exploration().statistics().isExhaustive(),
                    report.entry().signature() + " " + report.exploration().statistics());
        }));
    }

    @Test
    void intArithmetic() {
        assertFaithful("""
                public static int wrap(int a, int b) { return a > 2000000000 && b > 2000000000 ? a + b : a - b; }
                public static int multiply(int a) { return a == 123456789 ? a * a : -a; }
                public static int divide(int a, int b) { return a < -5 && b > 1 ? a / b : 7 / b; }
                public static int remainder(int a, int b) { return a < -5 && b > 3 ? a % b : 7 % b; }
                public static int minByMinusOne(int a, int b) {
                    return a == Integer.MIN_VALUE && b == -1 ? a / b + a % b : 0;
                }
                public static int bitwise(int a, int b) { return a == 0x5a5a && b == -4 ? (a & b) | (a ^ b) : ~a; }
                public static int shifts(int a, int b) {
                    if (a == -100 && b == 33) return (a << b) + (a >> b) + (a >>> b);
                    return a == -7 && b == -1 ? a >>> b : 0;
                }
                """);
    }

    @Test
    void longArithmetic() {
        assertFaithful("""
                public static long wrap(long a, long b) { return a > Long.MAX_VALUE - 3 && b == 9 ? a + b : a - b; }
                public static long multiply(long a) { return a == 5000000000L ? a * a : -a; }
                public static long divide(long a, long b) { return a < -5 && b > 1 ? a / b + a % b : 7 / b; }
                public static long bitwise(long a, long b) { return a == 0x5a5a5a5a5aL && b == -4 ? (a & b) | (a ^ b) : ~a; }
                public static long shifts(long a, int b) {
                    if (a == -100 && b == 65) return (a << b) + (a >> b) + (a >>> b);
                    return a == -7 && b == -1 ? a >>> b : 0;
                }
                public static int compare(long a, long b) { return a < b ? -1 : a == b ? 0 : 1; }
                public static long mixed(int a, long b) { a += b; return b == (1L << 32) + 5 ? a : (int) b; }
                """);
    }

    @Test
    void narrowTypes() {
        assertFaithful("""
                public static byte toByte(int a) { return a > 300 && a < 400 ? (byte) a : 1; }
                public static short toShort(int a) { return a > 40000 && a < 50000 ? (short) a : 1; }
                public static char toChar(int a) { return a < -5 && a > -9 ? (char) a : 'x'; }
                public static int parameters(byte a, short b, char c, boolean d) {
                    if (a < -100 && b < -30000 && c > 60000 && d) return a + b + c;
                    return d ? 1 : 0;
                }
                public static boolean not(boolean a) { return !a; }
                public static byte increment(byte a) { a++; return a == -128 ? a : 0; }
                """);
    }

    @Test
    void primitiveArrays() {
        assertFaithful("""
                public static int bytes(byte[] a) { return a[1] < -3 ? a[0] + a[1] : a.length; }
                public static int chars(char[] a, int i) { return a[i] == 0xffff ? a[i] : 0; }
                public static boolean booleans(boolean[] a, int i) { a[i] = !a[i]; return a[i]; }
                public static long longs(long[] a) { a[0] += 1L << 40; return a[0]; }
                public static short[] shorts(short[] a) { a[2] = (short) 70000; return a; }
                public static int aliased(int[] a, int i, int j) {
                    int[] b = a;
                    b[i] = 5;
                    a[j] = 7;
                    return a[i] == 7 && i == j ? 1 : a[i] == 5 && i != j ? 2 : 3;
                }
                public static int allocate(int n) { int[] a = new int[n]; return n == 3 ? a[2] : a.length; }
                public static int largeIndex(int i) { int[] a = new int[1000]; a[i] = 4; return a[i] + a[7]; }
                public static byte[] truncated(int v) { byte[] a = {1, 2}; a[1] = (byte) v; return a; }
                public static int[] copy(int[] a) { int[] b = a.clone(); if (b.length > 1) b[0] = 9; return a; }
                """);
    }

    @Test
    void nestedAndReferenceArrays() {
        assertFaithful("""
                public static int matrix(int i, int j) {
                    int[][] m = new int[2][3];
                    m[1][2] = 8;
                    return m[i][j];
                }
                public static int jagged(int i) { int[][] m = {{1}, null, {2, 3}}; return m[i][1]; }
                public static int[][] partial(int n) { return n > 0 && n < 3 ? new int[n][] : null; }
                public static Object store(boolean b) {
                    Object[] a = new String[1];
                    a[0] = b ? "x" : (Object) new int[0];
                    return a[0];
                }
                """);
    }

    @Test
    void unknownValuesAreCarriedAlong() {
        assertFaithful("""
                static class Patterns {
                    static final int BEFORE = Integer.bitCount(7);
                    static final java.util.regex.Pattern PATTERN = java.util.regex.Pattern.compile("x");
                }
                private static final double[] WEIGHTS = {0.5, 1.5};
                private static final Runnable ACTION = () -> { };
                private float ratio;
                public static double average(int[] a) { int s = 0; for (int v : a) s += v; return (double) s / a.length; }
                public static int weights(int i) { WEIGHTS[i] *= 2; return i > 0 ? WEIGHTS.length : 5; }
                public int fields(int x) { ratio = x / 2f; return x > 3 ? 1 : 2; }
                public static int copied(int n) { double[] d = new double[3]; System.arraycopy(WEIGHTS, 0, d, n, 2); return java.lang.reflect.Array.getLength(d); }
                public static int reflective(int[] a) { return 10 / java.lang.reflect.Array.getLength(a); }
                public static double root(int x) { return Math.sqrt(100 / x); }
                public static Object objects(boolean b) { return b ? Patterns.PATTERN : ACTION; }
                public static int partialInitializer(int x) { return x / (Patterns.BEFORE - 3 + x); }
                """);
    }

    @Test
    void controlFlow() {
        assertFaithful("""
                public static int table(int x) {
                    switch (x) { case 1: return 10; case 2: case 3: x = 30; break; case 5: return 50; default: return -1; }
                    return x + 1;
                }
                public static int lookup(int x) {
                    switch (x) { case -1000: return 1; case 7: return 2; case Integer.MAX_VALUE: return 3; default: return 4; }
                }
                public static int loop(byte n) { int r = 0; for (int i = 0; i < n && i < 9; i++) r += i; return r; }
                private static int fibonacci(int n) { return n < 2 ? n : fibonacci(n - 1) + fibonacci(n - 2); }
                public static int recursion(int n) { return n >= 0 && n < 6 ? fibonacci(n) : -1; }
                """);
    }

    @Test
    void exceptions() {
        assertFaithful("""
                static class Custom extends Exception { final int code; Custom(int code) { super("c" + code); this.code = code; } }
                public static int catches(int[] a, int i) {
                    try { return a[i] / i; }
                    catch (ArithmeticException e) { return -1; }
                    catch (IndexOutOfBoundsException e) { return -2; }
                }
                public static int finals(int x) {
                    int r = 0;
                    try { if (x == 3) throw new IllegalStateException(); r = 10 / x; }
                    finally { r += 5; if (x == 4) return r; }
                    return r;
                }
                public static int custom(int x) {
                    try { if (x > 5) throw new Custom(x); return 0; }
                    catch (Custom e) { return e.code == 9 ? 90 : 1; }
                }
                private static void fail(int x) throws Custom { if (x == 1) throw new Custom(x); }
                public static void propagates(int x) throws Custom { fail(x); }
                public static int multiline(int x) {
                    int y = 1;
                    return y
                        / x;
                }
                """);
    }

    @Test
    void objects() {
        assertFaithful("""
                interface Shape { int area(); default int twice() { return 2 * area(); } }
                static class Square implements Shape { int side; Square(int s) { side = s; } public int area() { return side * side; } }
                static class Unit extends Square { Unit() { super(1); } @Override public int area() { return super.area() + 10; } }
                enum Color { RED { int code() { return 3; } }, BLUE; int code() { return ordinal() + 5; } }
                static int counter = 7;
                static final int[] TABLE = {1, 2, 3};
                private int field = 4;
                private long wide;
                public static int dispatch(int x) {
                    Shape s = x > 3 ? new Square(3) : x == 0 ? new Unit() : null;
                    return s.twice();
                }
                public static int enums(int i) { return Color.values()[i].code(); }
                public static int statics(int x) { counter += x; TABLE[0]++; return x == 2 ? counter + TABLE[0] : 0; }
                public int instance(int x) { field += x; wide = field; return wide == 10 ? 1 : field; }
                public static int types(boolean b) {
                    Object o = b ? new Unit() : new int[2];
                    return o instanceof Square ? 1 : ((Shape) o).area();
                }
                """);
    }

    @Test
    void library() {
        assertFaithful("""
                public static int math(int a, int b) { return Math.max(Math.abs(a), Math.min(b, 5)); }
                public static int exact(int a, int b) { return Math.addExact(a, b); }
                public static int floorMod(int a) { return Math.floorMod(a, 7); }
                public static int bits(byte a) { return Integer.bitCount(a) == 3 ? Integer.highestOneBit(a) : 0; }
                public static int boxes(int a) { Integer x = a; Long y = 3L; return x.equals(5) ? x + y.intValue() : x.compareTo(9); }
                public static int fill(int[] a, int v) { Arrays.fill(a, v); return a.length > 1 ? a[1] : 0; }
                public static int[] copyOf(int[] a) { return Arrays.copyOf(a, 2); }
                public static int[] move(int[] a, int from) { System.arraycopy(a, from, a, 1, 2); return a; }
                public static int list(int a, int i) {
                    List<Integer> list = new ArrayList<>();
                    list.add(a);
                    list.add(a + 1);
                    list.remove(0);
                    return list.get(i);
                }
                public static int deque(int a) {
                    Deque<Integer> d = new ArrayDeque<>();
                    d.push(1);
                    d.addLast(a);
                    return a > 0 ? d.pop() : d.pollLast();
                }
                public static int text(int a) {
                    StringBuilder b = new StringBuilder().append(a).append("x");
                    String s = "v" + a + b + Integer.toString(a);
                    System.out.println(s);
                    return s == null ? 1 : a > 0 ? 2 : 3;
                }
                """);
    }
}
