package symprobe.report;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import symprobe.engine.EntryPoint;
import symprobe.engine.Exploration;
import symprobe.engine.PathCase;
import symprobe.engine.PathCase.Diverges;
import symprobe.replay.Verdict;
import symprobe.replay.Verdict.Status;

/** Everything found out about one entry method. */
public record MethodReport(Exploration exploration, List<CheckedCase> cases) {

    /** A test case together with the result of its replay. */
    public record CheckedCase(PathCase testCase, Verdict verdict) {}

    public EntryPoint entry() {
        return exploration.entry();
    }

    /** Defects that were reproduced on a real JVM, with one example for each of them. */
    public Map<Bug, PathCase> bugs() {
        Map<Bug, PathCase> examples = new LinkedHashMap<>();
        confirmed().filter(PathCase::isBug).forEach(c -> examples.putIfAbsent(Bug.of(c), c));
        return examples;
    }

    /** All cases that behaved as predicted, whether they show a defect or not. */
    public Stream<PathCase> confirmed() {
        return cases.stream().filter(c -> c.verdict().isConfirmed()).map(CheckedCase::testCase);
    }

    /** Confirmed cases that can be repeated in a test; code that never returns cannot. */
    public Stream<PathCase> regressionTests() {
        return confirmed().filter(c -> !(c.prediction() instanceof Diverges));
    }

    /** Cases in which the prediction was wrong or could not be checked. */
    public List<CheckedCase> unconfirmed() {
        return cases.stream().filter(c -> !c.verdict().isConfirmed()).toList();
    }

    public long mismatches() {
        return cases.stream().filter(c -> c.verdict().status() == Status.MISMATCH).count();
    }
}
