package symprobe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;
import picocli.CommandLine;

/** Runs the command line tool and checks the files that it writes. */
class OutputTest {

    @TempDir
    Path directory;

    private final StringWriter output = new StringWriter();

    private int run(String... arguments) {
        return new CommandLine(new Main())
                .setCaseInsensitiveEnumValuesAllowed(true)
                .setOut(new PrintWriter(output))
                .setErr(new PrintWriter(output))
                .execute(arguments);
    }

    @Test
    void generatedTestsCompileAndPass() throws Exception {
        Path tests = directory.resolve("tests");
        assertEquals(1, run("examples", "-t", tests.toString()));

        Path classes = Files.createDirectory(directory.resolve("classes"));
        List<String> arguments = new ArrayList<>(List.of(
                "-d", classes.toString(), "-cp", System.getProperty("java.class.path")));
        List<String> testClasses = new ArrayList<>();
        for (Path root : List.of(Path.of("examples"), tests)) {
            try (Stream<Path> files = Files.walk(root)) {
                files.filter(f -> f.toString().endsWith(".java")).forEach(f -> {
                    arguments.add(f.toString());
                    if (root.equals(tests)) {
                        String name = f.getFileName().toString();
                        testClasses.add("demo." + name.substring(0, name.length() - 5));
                    }
                });
            }
        }
        assertEquals(5, testClasses.size());
        assertEquals(0, ToolProvider.getSystemJavaCompiler()
                .run(null, null, null, arguments.toArray(String[]::new)));

        SummaryGeneratingListener summary = new SummaryGeneratingListener();
        try (URLClassLoader loader = new URLClassLoader(new URL[] {classes.toUri().toURL()})) {
            loader.setDefaultAssertionStatus(true);
            LauncherDiscoveryRequestBuilder request = LauncherDiscoveryRequestBuilder.request();
            for (String testClass : testClasses) {
                request.selectors(DiscoverySelectors.selectClass(loader.loadClass(testClass)));
            }
            LauncherFactory.create().execute(request.build(), summary);
        }
        StringWriter failures = new StringWriter();
        summary.getSummary().printFailuresTo(new PrintWriter(failures));
        assertEquals(0, summary.getSummary().getTestsFailedCount(), failures.toString());
        assertTrue(summary.getSummary().getTestsSucceededCount() > 50);
    }

    @Test
    void sarifPointsToTheSource() throws Exception {
        Path file = directory.resolve("reports/bugs.sarif");
        assertEquals(1, run("examples", "-m", "Numbers#average", "--sarif", file.toString()));
        JsonObject run = JsonParser.parseString(Files.readString(file)).getAsJsonObject()
                .getAsJsonArray("runs").get(0).getAsJsonObject();
        assertEquals(1, run.getAsJsonArray("results").size());
        JsonObject result = run.getAsJsonArray("results").get(0).getAsJsonObject();
        assertEquals("ArithmeticException", result.get("ruleId").getAsString());
        JsonObject location = result.getAsJsonArray("locations").get(0).getAsJsonObject()
                .getAsJsonObject("physicalLocation");
        assertEquals("examples/demo/Numbers.java",
                location.getAsJsonObject("artifactLocation").get("uri").getAsString());
        assertEquals(14, location.getAsJsonObject("region").get("startLine").getAsInt());
    }

    @Test
    void exitCodeTellsWhetherBugsWereFound() {
        assertEquals(0, run("examples", "-m", "demo.Numbers#clamp", "--strategy", "dfs", "-v"));
        assertTrue(output.toString().contains("complete: every path"));
        assertEquals(1, run("examples", "-m", "Numbers#average"));
    }

    @Test
    void invalidInputIsRejected() throws Exception {
        assertEquals(2, run("missing.java"));
        assertEquals(2, run("examples", "-m", "Numbers#missing"));
        assertEquals(2, run("examples", "--timeout", "0"));
        Path broken = Files.writeString(directory.resolve("Broken.java"), "class Broken {");
        assertEquals(2, run(broken.toString()));
        assertTrue(output.toString().contains("compilation failed"));
    }

    @Test
    void skippedMethodsAreListed() throws Exception {
        Path file = Files.writeString(directory.resolve("Text.java"),
                "class Text { static int size(String s) { return s.length(); } }");
        assertEquals(0, run(file.toString()));
        assertTrue(output.toString().contains("skipped Text#size"));
    }
}
