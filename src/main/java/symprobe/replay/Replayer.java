package symprobe.replay;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import symprobe.engine.EntryPoint;
import symprobe.engine.PathCase;
import symprobe.engine.PathCase.Diverges;
import symprobe.engine.PathCase.NotPredicted;
import symprobe.engine.PathCase.Returns;
import symprobe.engine.PathCase.SomeObject;
import symprobe.engine.PathCase.Throws;
import symprobe.replay.Verdict.Status;

/**
 * Checks predictions of the symbolic execution against the real behaviour of the program, which
 * runs in a {@link ReplayWorker} process. The process is replaced if the program hangs or exits.
 */
public final class Replayer implements AutoCloseable {

    private final List<Path> classPath;
    private final Duration timeout;
    private final ExecutorService reader = Executors.newCachedThreadPool(task -> {
        Thread thread = new Thread(task, "replay-reader");
        thread.setDaemon(true);
        return thread;
    });
    private Process process;
    private BufferedWriter requests;
    private BufferedReader answers;

    public Replayer(List<Path> classPath, Duration timeout) {
        this.classPath = List.copyOf(classPath);
        this.timeout = timeout;
    }

    /** Runs the entry method with the arguments of the test case and compares the results. */
    public Verdict verify(EntryPoint entry, PathCase testCase) throws IOException {
        if (process == null || !process.isAlive()) {
            start();
        }
        try {
            requests.write(request(entry, testCase).toString());
            requests.newLine();
            requests.flush();
            BufferedReader source = answers;
            String line = reader.submit(source::readLine)
                    .get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (line == null) {
                stop();
                return new Verdict(Status.ERROR, "the program terminated the JVM");
            }
            return compare(entry, testCase, JsonParser.parseString(line).getAsJsonObject());
        } catch (TimeoutException e) {
            stop();
            if (testCase.prediction() instanceof Diverges d && !d.recursion()) {
                return Verdict.CONFIRMED;
            }
            return new Verdict(Status.TIMEOUT, "no result after " + timeout.toMillis() + " ms");
        } catch (ExecutionException e) {
            stop();
            return new Verdict(Status.ERROR, e.getCause().toString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            stop();
            return new Verdict(Status.ERROR, "interrupted");
        }
    }

    private void start() throws IOException {
        List<String> command = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-ea", "-Xshare:auto", "-XX:TieredStopAtLevel=1",
                "-cp", System.getProperty("java.class.path"), ReplayWorker.class.getName()));
        classPath.forEach(entry -> command.add(new File(entry.toString()).getAbsolutePath()));
        process = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        requests = process.outputWriter(StandardCharsets.UTF_8);
        answers = process.inputReader(StandardCharsets.UTF_8);
    }

    private void stop() {
        if (process != null) {
            process.destroyForcibly();
            process = null;
        }
    }

    private static JsonObject request(EntryPoint entry, PathCase testCase) {
        JsonObject request = new JsonObject();
        request.addProperty("class", entry.method().owner().name.replace('/', '.'));
        request.addProperty("method", entry.method().node().name);
        request.addProperty("descriptor", entry.method().node().desc);
        JsonArray arguments = new JsonArray();
        testCase.arguments().forEach(a -> arguments.add(ValueCodec.encode(a)));
        request.add("arguments", arguments);
        return request;
    }

    private static Verdict compare(EntryPoint entry, PathCase testCase, JsonObject answer) {
        String kind = answer.get("kind").getAsString();
        if (kind.equals("error")) {
            return new Verdict(Status.ERROR, answer.get("message").getAsString());
        }
        if (testCase.prediction() instanceof Diverges expected) {
            boolean overflow = expected.recursion() && kind.equals("threw")
                    && answer.get("exception").getAsString().equals("java.lang.StackOverflowError");
            return overflow ? Verdict.CONFIRMED : new Verdict(Status.NOT_REPRODUCED, "");
        }
        boolean agrees;
        if (testCase.prediction() instanceof Throws expected) {
            agrees = kind.equals("threw")
                    && answer.get("exception").getAsString()
                            .equals(expected.exceptionClass().replace('/', '.'))
                    && (!answer.has("line")
                            || answer.get("line").getAsInt() == expected.origin().line());
        } else {
            Object expected = ((Returns) testCase.prediction()).value();
            agrees = kind.equals("returned");
            if (agrees && expected instanceof SomeObject) {
                agrees = !answer.has("value") || !answer.get("value").isJsonNull();
            } else if (agrees && !(expected instanceof NotPredicted)) {
                agrees = answer.has("value")
                        && (expected == null
                                ? answer.get("value").isJsonNull()
                                : Objects.deepEquals(expected,
                                        ValueCodec.decode(answer.get("value"), entry.returnType())));
            }
        }
        return agrees ? Verdict.CONFIRMED : new Verdict(Status.MISMATCH,
                "predicted " + testCase.prediction() + " but the program answered " + answer);
    }

    @Override
    public void close() {
        stop();
        reader.shutdownNow();
    }
}
