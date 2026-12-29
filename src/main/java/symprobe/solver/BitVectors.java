package symprobe.solver;

import com.microsoft.z3.ArrayExpr;
import com.microsoft.z3.BitVecExpr;
import com.microsoft.z3.BitVecNum;
import com.microsoft.z3.BitVecSort;
import com.microsoft.z3.BoolExpr;
import com.microsoft.z3.Context;
import com.microsoft.z3.Expr;
import com.microsoft.z3.Model;
import com.microsoft.z3.Params;

/**
 * Java integer arithmetic as Z3 bit-vector formulas.
 *
 * <p>Two's complement wrap-around, truncating division and masked shift distances match the JVM
 * exactly. Operations on constants are folded immediately, so concrete code stays concrete.
 */
public final class BitVectors {

    private final Context context;
    private final Params expandSelects;

    public BitVectors(Context context) {
        this.context = context;
        this.expandSelects = context.mkParams();
        this.expandSelects.add("expand_select_store", true);
    }

    public Context context() {
        return context;
    }

    public BitVecExpr constant(long value, int bits) {
        return context.mkBV(value, bits);
    }

    public BitVecExpr intConst(int value) {
        return constant(value, Integer.SIZE);
    }

    public BitVecExpr variable(String name, int bits) {
        return context.mkBVConst(name, bits);
    }

    // ---- arithmetic -----------------------------------------------------------------------------

    public BitVecExpr add(BitVecExpr a, BitVecExpr b) {
        return fold(context.mkBVAdd(a, b), a, b);
    }

    public BitVecExpr sub(BitVecExpr a, BitVecExpr b) {
        return fold(context.mkBVSub(a, b), a, b);
    }

    public BitVecExpr mul(BitVecExpr a, BitVecExpr b) {
        return fold(context.mkBVMul(a, b), a, b);
    }

    /** Signed division; the caller must have excluded a zero divisor. */
    public BitVecExpr div(BitVecExpr a, BitVecExpr b) {
        return fold(context.mkBVSDiv(a, b), a, b);
    }

    /** Signed remainder; the caller must have excluded a zero divisor. */
    public BitVecExpr rem(BitVecExpr a, BitVecExpr b) {
        return fold(context.mkBVSRem(a, b), a, b);
    }

    public BitVecExpr negate(BitVecExpr a) {
        return fold(context.mkBVNeg(a), a);
    }

    public BitVecExpr and(BitVecExpr a, BitVecExpr b) {
        return fold(context.mkBVAND(a, b), a, b);
    }

    public BitVecExpr or(BitVecExpr a, BitVecExpr b) {
        return fold(context.mkBVOR(a, b), a, b);
    }

    public BitVecExpr xor(BitVecExpr a, BitVecExpr b) {
        return fold(context.mkBVXOR(a, b), a, b);
    }

    /** {@code value << distance}, where the distance is an {@code int} as in the JVM. */
    public BitVecExpr shiftLeft(BitVecExpr value, BitVecExpr distance) {
        BitVecExpr d = shiftDistance(value, distance);
        return fold(context.mkBVSHL(value, d), value, d);
    }

    public BitVecExpr shiftRight(BitVecExpr value, BitVecExpr distance) {
        BitVecExpr d = shiftDistance(value, distance);
        return fold(context.mkBVASHR(value, d), value, d);
    }

    public BitVecExpr unsignedShiftRight(BitVecExpr value, BitVecExpr distance) {
        BitVecExpr d = shiftDistance(value, distance);
        return fold(context.mkBVLSHR(value, d), value, d);
    }

    /** The JVM only uses the low 5 (int) or 6 (long) bits of a shift distance. */
    private BitVecExpr shiftDistance(BitVecExpr value, BitVecExpr distance) {
        int bits = value.getSortSize();
        return resize(and(distance, intConst(bits - 1)), bits, false);
    }

    /** Truncates or extends to the given width. */
    public BitVecExpr resize(BitVecExpr a, int bits, boolean signed) {
        int from = a.getSortSize();
        if (bits == from) {
            return a;
        } else if (bits < from) {
            return fold(context.mkExtract(bits - 1, 0, a), a);
        }
        return fold(signed
                ? context.mkSignExt(bits - from, a)
                : context.mkZeroExt(bits - from, a), a);
    }

    /** Result of the {@code lcmp} instruction: -1, 0 or 1. */
    public BitVecExpr compare(BitVecExpr a, BitVecExpr b) {
        Expr<BitVecSort> equalOrGreater =
                context.mkITE(context.mkEq(a, b), intConst(0), intConst(1));
        return fold((BitVecExpr) context.mkITE(less(a, b), intConst(-1), equalOrGreater), a, b);
    }

    // ---- predicates -----------------------------------------------------------------------------

    public BoolExpr equal(BitVecExpr a, BitVecExpr b) {
        return simplify(context.mkEq(a, b));
    }

    public BoolExpr less(BitVecExpr a, BitVecExpr b) {
        return simplify(context.mkBVSLT(a, b));
    }

    public BoolExpr lessOrEqual(BitVecExpr a, BitVecExpr b) {
        return simplify(context.mkBVSLE(a, b));
    }

    public BoolExpr not(BoolExpr a) {
        return simplify(context.mkNot(a));
    }

    public BoolExpr or(BoolExpr... operands) {
        return simplify(context.mkOr(operands));
    }

    /** {@code min <= a <= max}, signed. */
    public BoolExpr inRange(BitVecExpr a, long min, long max) {
        int bits = a.getSortSize();
        return simplify(context.mkAnd(
                context.mkBVSLE(constant(min, bits), a), context.mkBVSLE(a, constant(max, bits))));
    }

    private static BoolExpr simplify(BoolExpr e) {
        return (BoolExpr) e.simplify();
    }

    // ---- arrays ---------------------------------------------------------------------------------

    // Every array starts as a constant array followed by stores. Reading then expands to a case
    // distinction over the stored elements, so the solver never sees the slower array theory.

    /** An array whose first {@code size} elements are independent variables. */
    public ArrayExpr<BitVecSort, BitVecSort> arrayVariable(String name, int size, int elementBits) {
        ArrayExpr<BitVecSort, BitVecSort> array = zeroArray(elementBits);
        for (int i = 0; i < size; i++) {
            array = store(array, intConst(i), variable(name + "[" + i + "]", elementBits));
        }
        return array;
    }

    public ArrayExpr<BitVecSort, BitVecSort> zeroArray(int elementBits) {
        return context.mkConstArray(context.mkBitVecSort(Integer.SIZE), constant(0, elementBits));
    }

    public BitVecExpr select(ArrayExpr<BitVecSort, BitVecSort> array, BitVecExpr index) {
        return (BitVecExpr) context.mkSelect(array, index).simplify(expandSelects);
    }

    public ArrayExpr<BitVecSort, BitVecSort> store(
            ArrayExpr<BitVecSort, BitVecSort> array, BitVecExpr index, BitVecExpr value) {
        return context.mkStore(array, index, value);
    }

    // ---- constants and models -------------------------------------------------------------------

    public static boolean isConstant(BitVecExpr e) {
        return e instanceof BitVecNum;
    }

    public static boolean isVariable(BitVecExpr e) {
        return e.isConst();
    }

    /** The value of a constant, interpreted as a signed number. */
    public static long valueOf(BitVecExpr constant) {
        int unused = Long.SIZE - constant.getSortSize();
        long raw = ((BitVecNum) constant).getBigInteger().longValue();
        return raw << unused >> unused;
    }

    /** Evaluates an expression in a model; unconstrained inputs default to zero. */
    public static long evaluate(Model model, BitVecExpr e) {
        return valueOf((BitVecExpr) model.eval(e, true));
    }

    private static BitVecExpr fold(BitVecExpr result, BitVecExpr... operands) {
        for (BitVecExpr operand : operands) {
            if (!isConstant(operand)) {
                return result;
            }
        }
        return (BitVecExpr) result.simplify();
    }
}
