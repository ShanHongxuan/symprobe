package symprobe.engine;

import java.time.Duration;

/**
 * Bounds that keep the exploration finite.
 *
 * @param loopBound how often one instruction may test a symbolic condition within one method
 *     activation
 * @param callDepth maximum number of frames on the call stack
 * @param maxSteps maximum number of instructions on one path
 * @param maxPaths maximum number of finished paths per entry method
 * @param maxArrayLength maximum length of array parameters
 * @param nullable whether array parameters may also be null
 * @param timeBudget time for exploring one entry method
 * @param solverTimeout time for a single solver query
 */
public record Limits(
        int loopBound,
        int callDepth,
        int maxSteps,
        int maxPaths,
        int maxArrayLength,
        boolean nullable,
        Duration timeBudget,
        Duration solverTimeout) {

    public static final Limits DEFAULT = new Limits(
            64, 64, 200_000, 5_000, 5, false, Duration.ofSeconds(20), Duration.ofSeconds(3));
}
