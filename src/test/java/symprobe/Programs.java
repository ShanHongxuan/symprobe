package symprobe;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.TreeSet;
import symprobe.engine.EntryPoint;
import symprobe.engine.Limits;
import symprobe.engine.Strategy;
import symprobe.program.Target;
import symprobe.report.MethodReport;

/** Analyses small programs given as source code. */
final class Programs {

    /** Small enough for fast tests, large enough for every program below. */
    static final Limits LIMITS = new Limits(
            64, 64, 200_000, 5_000, 4, false, Duration.ofSeconds(60), Duration.ofSeconds(10));

    private Programs() {}

    /** Analyses all methods of a class called {@code Program} with the given body. */
    static List<MethodReport> analyse(Path directory, String body) {
        return analyse(directory, body, LIMITS);
    }

    static List<MethodReport> analyse(Path directory, String body, Limits limits) {
        Path file = directory.resolve("Program.java");
        try {
            Files.writeString(file,
                    "import java.util.*;\npublic class Program {\n" + body + "\n}\n");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return analyse(List.of(file), limits);
    }

    static List<MethodReport> analyse(List<Path> inputs, Limits limits) {
        try (Target target = Target.open(inputs)) {
            return Analysis.run(target, EntryPoint.select(target.program(), null).entryPoints(),
                    limits, Strategy.COVERAGE, report -> { });
        } catch (IOException | Target.InputException e) {
            throw new AssertionError(e);
        }
    }

    /** Defects as {@code method: Kind@line}, sorted. */
    static List<String> bugs(List<MethodReport> reports) {
        TreeSet<String> bugs = new TreeSet<>();
        for (MethodReport report : reports) {
            report.bugs().keySet().forEach(bug -> bugs.add(report.entry().method().node().name
                    + ": " + bug.kind() + "@" + bug.origin().line()));
        }
        return List.copyOf(bugs);
    }
}
