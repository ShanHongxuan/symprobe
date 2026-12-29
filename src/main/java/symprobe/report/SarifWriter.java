package symprobe.report;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.objectweb.asm.tree.ClassNode;
import symprobe.engine.Origin;
import symprobe.engine.PathCase;
import symprobe.program.Target;

/**
 * Writes confirmed defects in the SARIF 2.1.0 format, which GitHub code scanning and most editors
 * can display.
 */
public final class SarifWriter {

    private static final String SCHEMA = "https://json.schemastore.org/sarif-2.1.0.json";

    private final Target target;

    public SarifWriter(Target target) {
        this.target = target;
    }

    public void write(List<MethodReport> reports, Path file) throws IOException {
        Set<String> rules = new TreeSet<>();
        JsonArray results = new JsonArray();
        for (MethodReport report : reports) {
            for (Map.Entry<Bug, PathCase> entry : report.bugs().entrySet()) {
                Bug bug = entry.getKey();
                String rule = bug.kind();
                rules.add(rule);
                JsonObject result = new JsonObject();
                result.addProperty("ruleId", rule);
                result.addProperty("level", "error");
                result.add("message", text(
                        rule + " when calling " + JavaSource.call(report.entry(), entry.getValue())));
                result.add("locations", array(location(bug.origin())));
                results.add(result);
            }
        }

        JsonArray ruleObjects = new JsonArray();
        for (String rule : rules) {
            JsonObject object = new JsonObject();
            object.addProperty("id", rule);
            object.add("shortDescription", text(rule.equals("InfiniteLoop") ? "Method does not return" : "Uncaught " + rule));
            ruleObjects.add(object);
        }
        JsonObject driver = new JsonObject();
        driver.addProperty("name", "SymProbe");
        driver.add("rules", ruleObjects);
        JsonObject tool = new JsonObject();
        tool.add("driver", driver);
        JsonObject run = new JsonObject();
        run.add("tool", tool);
        run.add("results", results);
        JsonObject log = new JsonObject();
        log.addProperty("$schema", SCHEMA);
        log.addProperty("version", "2.1.0");
        log.add("runs", array(run));

        Gson gson = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
        if (file.toAbsolutePath().getParent() != null) {
            Files.createDirectories(file.toAbsolutePath().getParent());
        }
        Files.writeString(file, gson.toJson(log) + "\n");
    }

    private JsonObject location(Origin origin) {
        JsonObject artifact = new JsonObject();
        artifact.addProperty("uri", uri(origin.className()));
        JsonObject physical = new JsonObject();
        physical.add("artifactLocation", artifact);
        if (origin.line() > 0) {
            JsonObject region = new JsonObject();
            region.addProperty("startLine", origin.line());
            physical.add("region", region);
        }
        JsonObject location = new JsonObject();
        location.add("physicalLocation", physical);
        return location;
    }

    /** Path of the source file relative to the working directory if it is known. */
    private String uri(String className) {
        ClassNode c = target.program().find(className).orElseThrow();
        Path workingDirectory = Path.of("").toAbsolutePath();
        return target.sourceOf(c)
                .map(source -> {
                    Path absolute = source.toAbsolutePath().normalize();
                    return absolute.startsWith(workingDirectory)
                            ? workingDirectory.relativize(absolute).toString().replace('\\', '/')
                            : absolute.toUri().toString();
                })
                .orElseGet(() -> className.substring(0, className.lastIndexOf('/') + 1)
                        + (c.sourceFile != null ? c.sourceFile : "Unknown.java"));
    }

    private static JsonObject text(String text) {
        JsonObject message = new JsonObject();
        message.addProperty("text", text);
        return message;
    }

    private static JsonArray array(JsonObject element) {
        JsonArray array = new JsonArray();
        array.add(element);
        return array;
    }
}
