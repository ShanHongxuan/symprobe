package symprobe.engine;

/** How a symbolic path ended. */
sealed interface Outcome {

    /** The entry method returned; {@code value} is null for {@code void}. */
    record Returned(Value value) implements Outcome {}

    /** An exception left the entry method. */
    record Threw(String exceptionClass, Origin origin) implements Outcome {}

    /** The engine gave up on the path. */
    record Abandoned(String reason) implements Outcome {
        static final Abandoned LOOP_BOUND = new Abandoned("loop bound reached");
        static final Abandoned CALL_DEPTH = new Abandoned("call depth limit reached");
        static final Abandoned STEP_LIMIT = new Abandoned("instruction limit reached");
        static final Abandoned SOLVER = new Abandoned("solver gave up");

        /** Whether the path may be infinite. */
        boolean suggestsDivergence() {
            return this == LOOP_BOUND || this == CALL_DEPTH || this == STEP_LIMIT;
        }
    }
}
