package symprobe.engine;

import com.microsoft.z3.BitVecExpr;
import com.microsoft.z3.BoolExpr;
import com.microsoft.z3.Model;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.objectweb.asm.Type;
import symprobe.engine.HeapObject.PrimitiveArray;
import symprobe.engine.HeapObject.ReferenceArray;
import symprobe.engine.Outcome.Abandoned;
import symprobe.engine.Outcome.Returned;
import symprobe.engine.Outcome.Threw;
import symprobe.engine.PathCase.Diverges;
import symprobe.engine.PathCase.NotPredicted;
import symprobe.engine.PathCase.Prediction;
import symprobe.engine.PathCase.Returns;
import symprobe.engine.PathCase.SomeObject;
import symprobe.engine.PathCase.Throws;
import symprobe.engine.Value.IntValue;
import symprobe.engine.Value.LongValue;
import symprobe.engine.Value.RefValue;
import symprobe.engine.Value.UnknownValue;
import symprobe.solver.BitVectors;
import symprobe.solver.PathCondition;
import symprobe.solver.PathSolver;

/**
 * Turns a finished path into a concrete test case, preferring short arrays and small numbers over
 * the arbitrary values of a solver model.
 */
final class InputConcretizer {

    private static final long[] MAGNITUDES = {0, 1, 9, 99, 9_999};
    /** Longer results are not compared, to keep generated tests readable. */
    private static final int MAX_COMPARED_ARRAY = 100;

    /** Time spent on nicer inputs per entry method; afterwards solver models are used as they are. */
    private static final Duration BUDGET = Duration.ofSeconds(5);

    private final BitVectors bits;
    private final PathSolver solver;
    private final long deadline = System.nanoTime() + BUDGET.toNanos();

    InputConcretizer(BitVectors bits, PathSolver solver) {
        this.bits = bits;
        this.solver = solver;
    }

    PathCase concretize(State s, EntryPoint entry) {
        Model model = simplestSolution(s);
        List<Object> arguments = new ArrayList<>();
        for (Input input : s.inputs) {
            if (input instanceof Input.Scalar scalar) {
                arguments.add(box(scalar.type(), BitVectors.evaluate(model, scalar.variable())));
            } else if (input instanceof Input.Array array) {
                arguments.add(evaluateArray(model, array.initial(), Integer.MAX_VALUE));
            } else {
                arguments.add(null);
            }
        }
        return new PathCase(arguments, predict(s, entry, model));
    }

    private Prediction predict(State s, EntryPoint entry, Model model) {
        if (s.outcome instanceof Abandoned abandoned) {
            return new Diverges(
                    abandoned == Abandoned.CALL_DEPTH, PathOperations.divergencePosition(s));
        } else if (s.outcome instanceof Threw threw) {
            return new Throws(threw.exceptionClass(), threw.origin());
        }
        Value value = ((Returned) s.outcome).value();
        if (value == null) {
            return new Returns(null);
        } else if (value instanceof IntValue i) {
            return new Returns(box(entry.returnType(), BitVectors.evaluate(model, i.expr())));
        } else if (value instanceof LongValue l) {
            return new Returns(BitVectors.evaluate(model, l.expr()));
        }
        if (value instanceof UnknownValue) {
            return new Returns(new NotPredicted());
        }
        RefValue ref = (RefValue) value;
        if (ref.isNull()) {
            return new Returns(null);
        }
        Object array = s.deref(ref) instanceof PrimitiveArray primitive
                ? evaluateArray(model, primitive, MAX_COMPARED_ARRAY) : null;
        return new Returns(array != null ? array : new SomeObject());
    }

    // ---- simplification -------------------------------------------------------------------------

    /** Fixes the inputs one after the other to the simplest value the path allows. */
    private Model simplestSolution(State s) {
        Search search = new Search(s.path, s.witness);
        for (Input input : s.inputs) {
            if (input instanceof Input.Scalar scalar) {
                search.simplify(scalar.variable(), scalar.type() == Type.CHAR_TYPE);
            } else if (input instanceof Input.Array array) {
                BitVecExpr length = array.initial().length();
                search.minimize(length);
                int fixed = (int) BitVectors.evaluate(search.model, length);
                for (int i = 0; i < fixed; i++) {
                    search.simplify(bits.select(array.initial().contents(), bits.intConst(i)),
                            array.initial().element() == 'C');
                }
            }
        }
        return search.model;
    }

    private final class Search {
        private PathCondition path;
        private Model model;

        Search(PathCondition path, Model model) {
            this.path = path;
            this.model = model;
        }

        /** Fixes a variable that is not negative to its smallest value. */
        void minimize(BitVecExpr variable) {
            long value = 0;
            while (!restrict(variable, value, value) && value < BitVectors.evaluate(model, variable)) {
                value++;
            }
            fix(variable);
        }

        /** Fixes a variable to a small number or a readable character if possible. */
        void simplify(BitVecExpr variable, boolean isCharacter) {
            if (isCharacter) {
                if (!restrict(variable, 'a', 'z')) {
                    restrict(variable, ' ', '~');
                }
            } else {
                long largest = (1L << (variable.getSortSize() - 1)) - 1;
                for (long magnitude : MAGNITUDES) {
                    if (magnitude > largest || restrict(variable, 0, magnitude)
                            || restrict(variable, -magnitude, 0)) {
                        break;
                    }
                }
            }
            fix(variable);
        }

        private void fix(BitVecExpr variable) {
            long value = BitVectors.evaluate(model, variable);
            path = path.and(bits.equal(variable, bits.constant(value, variable.getSortSize())));
        }

        private boolean restrict(BitVecExpr variable, long min, long max) {
            long value = BitVectors.evaluate(model, variable);
            if (min <= value && value <= max) {
                return true;
            }
            if (System.nanoTime() >= deadline) {
                return false;
            }
            BoolExpr range = bits.inRange(variable, min, max);
            PathSolver.Result result = solver.check(path, range);
            if (result.isSat()) {
                model = result.model();
            }
            return result.isSat();
        }
    }

    // ---- conversion to Java values --------------------------------------------------------------

    private static Object box(Type type, long value) {
        return switch (type.getSort()) {
            case Type.BOOLEAN -> value != 0;
            case Type.BYTE -> (byte) value;
            case Type.CHAR -> (char) value;
            case Type.SHORT -> (short) value;
            case Type.INT -> (int) value;
            case Type.LONG -> value;
            default -> throw new IllegalArgumentException(type.toString());
        };
    }

    /** Returns a Java array, or null if it is longer than the limit. */
    private Object evaluateArray(Model model, PrimitiveArray array, int maxLength) {
        int length = (int) BitVectors.evaluate(model, array.length());
        if (length > maxLength) {
            return null;
        }
        Type element = Type.getType(String.valueOf(array.element()));
        Object result = switch (array.element()) {
            case 'Z' -> new boolean[length];
            case 'B' -> new byte[length];
            case 'C' -> new char[length];
            case 'S' -> new short[length];
            case 'I' -> new int[length];
            default -> new long[length];
        };
        for (int i = 0; i < length; i++) {
            long value = BitVectors.evaluate(
                    model, bits.select(array.contents(), bits.intConst(i)));
            java.lang.reflect.Array.set(result, i, box(element, value));
        }
        return result;
    }
}
