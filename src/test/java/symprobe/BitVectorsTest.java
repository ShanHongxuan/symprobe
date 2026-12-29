package symprobe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.microsoft.z3.BitVecExpr;
import com.microsoft.z3.Context;
import java.util.function.BinaryOperator;
import java.util.function.IntBinaryOperator;
import java.util.function.LongBinaryOperator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import symprobe.solver.BitVectors;

/** Compares the formulas with Java's own arithmetic, especially at the borders of the range. */
class BitVectorsTest {

    private static final long[] VALUES = {
        0, 1, -1, 2, -2, 7, -7, 31, 32, 33, 63, 64, 255, -256,
        Integer.MAX_VALUE, Integer.MIN_VALUE, Long.MAX_VALUE, Long.MIN_VALUE
    };

    private final Context context = new Context();
    private final BitVectors bits = new BitVectors(context);

    @AfterEach
    void close() {
        context.close();
    }

    private void checkInt(BinaryOperator<BitVecExpr> formula, IntBinaryOperator java, boolean zero) {
        for (long a : VALUES) {
            for (long b : VALUES) {
                if (zero || (int) b != 0) {
                    BitVecExpr result =
                            formula.apply(bits.intConst((int) a), bits.intConst((int) b));
                    assertTrue(BitVectors.isConstant(result));
                    assertEquals(java.applyAsInt((int) a, (int) b), BitVectors.valueOf(result),
                            (int) a + ", " + (int) b);
                }
            }
        }
    }

    private void checkLong(BinaryOperator<BitVecExpr> formula, LongBinaryOperator java) {
        for (long a : VALUES) {
            for (long b : VALUES) {
                if (b != 0) {
                    BitVecExpr result = formula.apply(bits.constant(a, 64), bits.constant(b, 64));
                    assertEquals(java.applyAsLong(a, b), BitVectors.valueOf(result), a + ", " + b);
                }
            }
        }
    }

    @Test
    void intOperations() {
        checkInt(bits::add, (a, b) -> a + b, true);
        checkInt(bits::sub, (a, b) -> a - b, true);
        checkInt(bits::mul, (a, b) -> a * b, true);
        checkInt(bits::div, (a, b) -> a / b, false);
        checkInt(bits::rem, (a, b) -> a % b, false);
        checkInt(bits::and, (a, b) -> a & b, true);
        checkInt(bits::or, (a, b) -> a | b, true);
        checkInt(bits::xor, (a, b) -> a ^ b, true);
        checkInt(bits::shiftLeft, (a, b) -> a << b, true);
        checkInt(bits::shiftRight, (a, b) -> a >> b, true);
        checkInt(bits::unsignedShiftRight, (a, b) -> a >>> b, true);
    }

    @Test
    void longOperations() {
        checkLong(bits::add, (a, b) -> a + b);
        checkLong(bits::mul, (a, b) -> a * b);
        checkLong(bits::div, (a, b) -> a / b);
        checkLong(bits::rem, (a, b) -> a % b);
        checkLong((a, b) -> bits.resize(bits.compare(a, b), 64, true), Long::compare);
        checkLong((a, b) -> bits.shiftLeft(a, bits.resize(b, 32, true)), (a, b) -> a << (int) b);
    }

    @Test
    void conversions() {
        for (long v : VALUES) {
            BitVecExpr e = bits.constant(v, 64);
            assertEquals((int) v, BitVectors.valueOf(bits.resize(e, 32, true)));
            assertEquals((byte) v, BitVectors.valueOf(bits.resize(e, 8, true)));
            assertEquals((char) v,
                    BitVectors.valueOf(bits.resize(bits.resize(e, 16, false), 32, false)));
        }
    }
}
