package symprobe;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParameterException;
import picocli.CommandLine.Spec;
import symprobe.engine.EntryPoint;
import symprobe.engine.Limits;
import symprobe.engine.Strategy;
import symprobe.program.Target;
import symprobe.report.ConsoleReporter;
import symprobe.report.JUnitWriter;
import symprobe.report.MethodReport;
import symprobe.report.SarifWriter;

/** Command line interface. */
@Command(
        name = "symprobe",
        version = "symprobe 1.0.0",
        mixinStandardHelpOptions = true,
        sortOptions = false,
        description = "Finds crashing inputs in Java code by symbolic execution and generates tests.",
        exitCodeListHeading = "%nExit codes:%n",
        exitCodeList = {
            "0:no bug found",
            "1:at least one bug confirmed",
            "2:invalid arguments or input that does not compile"
        })
public final class Main implements Callable<Integer> {

    private static final int EXIT_BUGS = 1;

    // Used as default values below; annotations need compile-time constants.
    private static final String DEFAULT = "${DEFAULT-VALUE}";

    @Spec
    private CommandSpec spec;

    @Parameters(arity = "1..*", paramLabel = "INPUT",
            description = ".java files, .jar files, or directories with sources or classes")
    private List<Path> inputs;

    @Option(names = {"-m", "--method"}, paramLabel = "CLASS[#METHOD]",
            description = "analyse only this class or method")
    private String filter;

    @Option(names = {"-t", "--tests"}, paramLabel = "DIR",
            description = "write JUnit 5 tests to this directory")
    private Path testDirectory;

    @Option(names = "--sarif", paramLabel = "FILE", description = "write bugs as a SARIF report")
    private Path sarifFile;

    @Option(names = {"-v", "--verbose"}, description = "also list test cases without a bug")
    private boolean verbose;

    @Option(names = "--nullable", description = "also try null for array parameters")
    private boolean nullable;

    @Option(names = "--strategy", defaultValue = "COVERAGE",
            description = "search order: ${COMPLETION-CANDIDATES} (default: " + DEFAULT + ")")
    private Strategy strategy;

    @Option(names = "--max-array", paramLabel = "N", defaultValue = "5",
            description = "maximum length of array parameters (default: " + DEFAULT + ")")
    private int maxArrayLength;

    @Option(names = "--loop-bound", paramLabel = "N", defaultValue = "64",
            description = "maximum number of symbolic tests by one instruction per call"
                    + " (default: " + DEFAULT + ")")
    private int loopBound;

    @Option(names = "--max-paths", paramLabel = "N", defaultValue = "5000",
            description = "maximum number of paths per method (default: " + DEFAULT + ")")
    private int maxPaths;

    @Option(names = "--timeout", paramLabel = "SECONDS", defaultValue = "20",
            description = "time budget per method (default: " + DEFAULT + ")")
    private int timeoutSeconds;

    public static void main(String[] args) {
        CommandLine command = new CommandLine(new Main()).setCaseInsensitiveEnumValuesAllowed(true);
        System.exit(command.execute(args));
    }

    @Override
    public Integer call() throws IOException {
        requirePositive("--loop-bound", loopBound);
        requirePositive("--max-paths", maxPaths);
        requirePositive("--timeout", timeoutSeconds);
        if (maxArrayLength < 0) {
            throw new ParameterException(spec.commandLine(), "--max-array must not be negative");
        }
        Limits limits = new Limits(loopBound, Limits.DEFAULT.callDepth(), Limits.DEFAULT.maxSteps(),
                maxPaths, maxArrayLength, nullable, Duration.ofSeconds(timeoutSeconds),
                Limits.DEFAULT.solverTimeout());
        PrintWriter out = spec.commandLine().getOut();

        try (Target target = Target.open(inputs)) {
            EntryPoint.Selection selection = EntryPoint.select(target.program(), filter);
            if (selection.entryPoints().isEmpty() && selection.skipped().isEmpty()) {
                throw new ParameterException(spec.commandLine(),
                        filter == null ? "no methods to analyse" : "no method matches " + filter);
            }
            ConsoleReporter console = new ConsoleReporter(out, verbose);
            List<MethodReport> reports = Analysis.run(
                    target, selection.entryPoints(), limits, strategy, console::print);
            console.printSummary(reports, selection.skipped());
            if (testDirectory != null) {
                for (Path file : new JUnitWriter(target.program()).write(reports, testDirectory)) {
                    out.println("wrote " + file);
                }
            }
            if (sarifFile != null) {
                new SarifWriter(target).write(reports, sarifFile);
                out.println("wrote " + sarifFile);
            }
            out.flush();
            boolean foundBugs = reports.stream().anyMatch(r -> !r.bugs().isEmpty());
            return foundBugs ? EXIT_BUGS : CommandLine.ExitCode.OK;
        } catch (Target.InputException e) {
            throw new ParameterException(spec.commandLine(), e.getMessage());
        }
    }

    private void requirePositive(String option, int value) {
        if (value < 1) {
            throw new ParameterException(spec.commandLine(), option + " must be positive");
        }
    }
}
