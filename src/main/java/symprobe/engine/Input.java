package symprobe.engine;

import com.microsoft.z3.BitVecExpr;
import org.objectweb.asm.Type;
import symprobe.engine.HeapObject.PrimitiveArray;

/**
 * The initial symbolic value of an entry parameter. It is kept apart from the program state, so
 * that later assignments and array writes do not affect the input reported to the user.
 */
sealed interface Input {

    /** An integral or boolean parameter; {@code long} has 64 bits, everything else 32. */
    record Scalar(Type type, BitVecExpr variable) implements Input {}

    /** A non-null array parameter. */
    record Array(PrimitiveArray initial) implements Input {}

    /** An array parameter that is null on this path. */
    record Null() implements Input {}
}
