package symprobe.engine;

import com.microsoft.z3.BitVecExpr;

/**
 * A value on the operand stack, in a local variable or in a field.
 *
 * <p>Numbers are symbolic; references are always concrete, because a path is split whenever a
 * reference could denote different objects.
 */
sealed interface Value {

    /** Slots taken by the value in the JVM: 2 for {@code long}, otherwise 1. */
    default int words() {
        return 1;
    }

    /** A 32-bit value: {@code int} and all narrower types, including {@code boolean}. */
    record IntValue(BitVecExpr expr) implements Value {}

    /** A 64-bit value. */
    record LongValue(BitVecExpr expr) implements Value {
        @Override
        public int words() {
            return 2;
        }
    }

    /**
     * A value that is not modelled: a floating-point number or some library object. It may be copied
     * and stored, but a path that depends on it is abandoned.
     *
     * @param reason the unsupported feature it stems from
     */
    record UnknownValue(int words, boolean isReference, String reason) implements Value {
        static UnknownValue reference(String reason) {
            return new UnknownValue(1, true, reason);
        }

        /** A {@code float} or, with two words, a {@code double}. */
        static UnknownValue floatingPoint(int words) {
            return new UnknownValue(words, false, "floating-point arithmetic");
        }
    }

    /** A heap address, or null for address 0. */
    record RefValue(int address) implements Value {
        static final RefValue NULL = new RefValue(0);

        boolean isNull() {
            return address == 0;
        }
    }
}
