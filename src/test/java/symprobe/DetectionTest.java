package symprobe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import symprobe.engine.Exploration.Statistics;
import symprobe.engine.Limits;
import symprobe.report.MethodReport;

/** Checks which defects are reported and how incomplete results are described. */
class DetectionTest {

    @TempDir
    Path directory;

    @Test
    void examplesHaveExactlyTheDocumentedBugs() {
        assertEquals(List.of(
                "average: ArithmeticException@14",
                "binarySearch: ArrayIndexOutOfBoundsException@32",
                "bucket: AssertionError@23",
                "dayOfYear: ArrayIndexOutOfBoundsException@19",
                "exercise: ArrayIndexOutOfBoundsException@32",
                "isTriangle: AssertionError@33",
                "last: ArrayIndexOutOfBoundsException@32",
                "parse: ArrayIndexOutOfBoundsException@31",
                "parse: InfiniteLoop@27"),
                Programs.bugs(Programs.analyse(List.of(Path.of("examples")), Limits.DEFAULT)));
    }

    @Test
    void deliberateExceptionsAreNotBugs() {
        List<MethodReport> reports = Programs.analyse(directory, """
                public static void validate(int x) { if (x < 0) throw new IllegalArgumentException("x"); }
                public static void check(int x) { assert x != 77; }
                """);
        assertEquals(List.of("check: AssertionError@4"), Programs.bugs(reports));
        assertEquals(2, reports.get(0).confirmed().count());
    }

    @Test
    void findsInputsThatRandomTestingWouldMiss() {
        List<MethodReport> reports = Programs.analyse(directory, """
                public static int magic(int a, int b) {
                    if (a * 31 + b == 0xf33b41d && (a ^ b) == 0x0f0f0f0f) return 1 / (a - a);
                    return 0;
                }
                """);
        assertEquals(List.of("magic: ArithmeticException@4"), Programs.bugs(reports));
    }

    @Test
    void distinguishesInfiniteFromLongLoops() {
        List<MethodReport> reports = Programs.analyse(directory, """
                public static int infinite(int n) {
                    int i = 0;
                    while (i != n) { if (n == 5) continue; if (i > 9) return 1; i++; }
                    return 0;
                }
                public static int finite(int n) { int i = 0; while (i < n) i++; return i; }
                """);
        assertEquals(List.of("infinite: InfiniteLoop@5"), Programs.bugs(reports));
        assertEquals(List.of(), reports.get(1).unconfirmed());
        assertFalse(reports.get(1).exploration().statistics().isExhaustive());
    }

    @Test
    void findsInfiniteRecursion() {
        List<MethodReport> reports = Programs.analyse(directory, """
                public static int factorial(int n) { return n == 0 ? 1 : n * factorial(n - 1); }
                public static int endless(int n) { return n > 0 ? endless(n) : 0; }
                """);
        assertTrue(Programs.bugs(reports).contains("endless: StackOverflowError@4"));
    }

    @Test
    void nullArraysAreOptional() {
        String body = "public static int length(int[] a) { return a.length; }";
        assertEquals(List.of(), Programs.bugs(Programs.analyse(directory, body)));
        Limits nullable = new Limits(64, 64, 200_000, 5_000, 4, true,
                Duration.ofSeconds(60), Duration.ofSeconds(10));
        assertEquals(List.of("length: NullPointerException@3"),
                Programs.bugs(Programs.analyse(directory, body, nullable)));
    }

    @Test
    void unsupportedCodeIsReportedInsteadOfGuessed() {
        List<MethodReport> reports = Programs.analyse(directory, """
                public static int mixed(int x) { if (x > 0) return (int) (x * 0.5); return 10 / x; }
                """);
        Statistics statistics = reports.get(0).exploration().statistics();
        assertFalse(statistics.isExhaustive());
        assertEquals(1, statistics.abandoned().get("unsupported: floating-point arithmetic"));
        assertEquals(List.of("mixed: ArithmeticException@3"), Programs.bugs(reports));
    }

    @Test
    void prefersSimpleInputs() {
        List<MethodReport> reports = Programs.analyse(directory, """
                public static int pick(int[] a, int x) { return a.length > 1 && x > 3 ? 1 / a[1] : 0; }
                """);
        List<Object> input = reports.get(0).bugs().values().iterator().next().arguments();
        assertEquals("[0, 0]", java.util.Arrays.toString((int[]) input.get(0)));
        assertTrue((int) input.get(1) <= 9);
    }
}
