package symprobe;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import symprobe.engine.EntryPoint;
import symprobe.engine.Exploration;
import symprobe.engine.Explorer;
import symprobe.engine.Limits;
import symprobe.engine.PathCase;
import symprobe.engine.PathCase.Diverges;
import symprobe.engine.PathCase.Prediction;
import symprobe.engine.Strategy;
import symprobe.program.Target;
import symprobe.replay.Replayer;
import symprobe.replay.Verdict;
import symprobe.report.MethodReport;
import symprobe.report.MethodReport.CheckedCase;

/** Runs the whole pipeline: explore each entry method, then replay the resulting test cases. */
public final class Analysis {

    private static final Duration REPLAY_TIMEOUT = Duration.ofSeconds(3);

    private Analysis() {}

    /**
     * Analyses the given entry points.
     *
     * @param progress called with each report as soon as it is available
     */
    public static List<MethodReport> run(Target target, List<EntryPoint> entryPoints, Limits limits,
            Strategy strategy, Consumer<MethodReport> progress) throws IOException {
        Explorer explorer = new Explorer(target.program(), limits, strategy);
        List<MethodReport> reports = new ArrayList<>();
        try (Replayer replayer = new Replayer(target.classPath(), REPLAY_TIMEOUT)) {
            for (EntryPoint entry : entryPoints) {
                Exploration exploration = explorer.explore(entry);
                List<CheckedCase> cases = new ArrayList<>();
                Set<Prediction> confirmed = new HashSet<>();
                for (PathCase testCase : exploration.cases()) {
                    // Waiting for a timeout is slow, so one example of an infinite loop is enough.
                    if (testCase.prediction() instanceof Diverges
                            && confirmed.contains(testCase.prediction())) {
                        continue;
                    }
                    Verdict verdict = replayer.verify(entry, testCase);
                    if (verdict.status() == Verdict.Status.NOT_REPRODUCED) {
                        continue;
                    }
                    if (verdict.isConfirmed()) {
                        confirmed.add(testCase.prediction());
                    }
                    cases.add(new CheckedCase(testCase, verdict));
                }
                MethodReport report = new MethodReport(exploration, cases);
                reports.add(report);
                progress.accept(report);
            }
        }
        return reports;
    }
}
