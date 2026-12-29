package symprobe.report;

import java.io.PrintWriter;
import java.util.List;
import org.objectweb.asm.Type;
import symprobe.engine.EntryPoint.Skipped;
import symprobe.engine.Exploration.Statistics;
import symprobe.engine.PathCase;
import symprobe.engine.PathCase.NotPredicted;
import symprobe.engine.PathCase.Returns;
import symprobe.engine.PathCase.SomeObject;
import symprobe.engine.PathCase.Throws;

/** Prints results for humans. */
public final class ConsoleReporter {

    private final PrintWriter out;
    private final boolean verbose;

    /**
     * @param verbose whether to list every test case instead of defects only
     */
    public ConsoleReporter(PrintWriter out, boolean verbose) {
        this.out = out;
        this.verbose = verbose;
    }

    public void print(MethodReport report) {
        Statistics statistics = report.exploration().statistics();
        out.printf("%s%n", report.entry().signature());
        report.bugs().forEach((bug, example) ->
                out.printf("  BUG   %s at %s%n        input: %s%n",
                        bug.kind(), bug.origin(), JavaSource.call(report.entry(), example)));
        if (verbose) {
            report.confirmed().filter(c -> !c.isBug()).forEach(c ->
                    out.printf("  case  %s -> %s%n", JavaSource.call(report.entry(), c), result(report, c)));
        }
        for (MethodReport.CheckedCase c : report.unconfirmed()) {
            out.printf("  ?     %s: %s (%s)%n", c.verdict().status(),
                    JavaSource.call(report.entry(), c.testCase()), c.verdict().detail());
        }
        out.printf("  %d paths, %s, %d tests, %.1f s%n", statistics.paths(), coverage(statistics),
                report.regressionTests().count(), statistics.elapsed().toMillis() / 1000.0);
        if (statistics.isExhaustive()) {
            out.println("  complete: every path within the input bounds was explored");
        } else {
            printGaps(statistics);
        }
        out.println();
        out.flush();
    }

    private static String coverage(Statistics statistics) {
        return statistics.totalBranches() == 0
                ? "no branches"
                : statistics.coveredBranches() + "/" + statistics.totalBranches() + " branches";
    }

    private void printGaps(Statistics statistics) {
        statistics.abandoned().forEach((reason, count) ->
                out.printf("  incomplete: %d path(s) dropped, %s%n", count, reason));
        if (statistics.pending() > 0) {
            out.printf("  incomplete: %d path(s) not explored within the budget%n",
                    statistics.pending());
        }
        if (statistics.solverTimeouts() > 0) {
            out.printf("  incomplete: %d solver timeout(s)%n", statistics.solverTimeouts());
        }
    }

    private static String result(MethodReport report, PathCase testCase) {
        if (testCase.prediction() instanceof Throws t) {
            return "throws " + JavaSource.simpleName(t.exceptionClass());
        }
        if (report.entry().returnType() == Type.VOID_TYPE) {
            return "returns";
        }
        Object value = ((Returns) testCase.prediction()).value();
        if (value instanceof NotPredicted) {
            return "returns a value that is not modelled";
        }
        return value instanceof SomeObject ? "an object" : JavaSource.expression(value);
    }

    /** Prints totals over all methods. */
    public void printSummary(List<MethodReport> reports, List<Skipped> skipped) {
        for (Skipped s : skipped) {
            out.printf("skipped %s: %s%n", s.method(), s.reason());
        }
        long bugs = reports.stream().flatMap(r -> r.bugs().keySet().stream()).distinct()
                .count(); // methods may share a defect
        long tests = reports.stream().mapToLong(r -> r.regressionTests().count()).sum();
        long complete = reports.stream()
                .filter(r -> r.exploration().statistics().isExhaustive()).count();
        out.printf("%d method(s) analysed (%d completely), %d skipped, %d bug(s), %d test(s)%n",
                reports.size(), complete, skipped.size(), bugs, tests);
        out.flush();
    }
}
