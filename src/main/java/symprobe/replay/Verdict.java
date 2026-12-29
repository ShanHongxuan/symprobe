package symprobe.replay;

/**
 * Result of running a test case on a real JVM.
 *
 * @param status whether reality agreed with the prediction
 * @param detail explanation if it did not, otherwise empty
 */
public record Verdict(Status status, String detail) {

    /** Possible results of a replay. */
    public enum Status {
        /** The program behaved exactly as predicted. */
        CONFIRMED,
        /** The program behaved differently, which points to a defect in this tool. */
        MISMATCH,
        /** A suspected infinite loop or recursion turned out to be finite. */
        NOT_REPRODUCED,
        /** The program did not finish in time. */
        TIMEOUT,
        /** The program could not be started. */
        ERROR
    }

    static final Verdict CONFIRMED = new Verdict(Status.CONFIRMED, "");

    public boolean isConfirmed() {
        return status == Status.CONFIRMED;
    }
}
