package symprobe.engine;

import com.microsoft.z3.ArrayExpr;
import com.microsoft.z3.BitVecExpr;
import com.microsoft.z3.BitVecSort;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** An immutable heap object. Writing creates a new version, so forked paths can share the rest. */
sealed interface HeapObject {

    /** Runtime class: an internal name, or a descriptor for arrays. */
    String type();

    /** An ordinary object. Fields that were never written are absent and read as default values. */
    record Instance(String type, Map<String, Value> fields) implements HeapObject {
        Instance(String type) {
            this(type, Map.of());
        }

        Instance with(String field, Value value) {
            Map<String, Value> updated = new HashMap<>(fields);
            updated.put(field, value);
            return new Instance(type, updated);
        }
    }

    /** An array of an integral primitive type; both length and contents may be symbolic. */
    record PrimitiveArray(char element, BitVecExpr length, ArrayExpr<BitVecSort, BitVecSort> contents)
            implements HeapObject {
        @Override
        public String type() {
            return "[" + element;
        }

        PrimitiveArray withContents(ArrayExpr<BitVecSort, BitVecSort> updated) {
            return new PrimitiveArray(element, length, updated);
        }

        static int elementBits(char element) {
            return switch (element) {
                case 'Z', 'B' -> Byte.SIZE;
                case 'C', 'S' -> Short.SIZE;
                case 'I' -> Integer.SIZE;
                case 'J' -> Long.SIZE;
                default -> throw new IllegalArgumentException("element type " + element);
            };
        }
    }

    /** A {@code float[]} or {@code double[]}; only its length is tracked. */
    record FloatingPointArray(String type, BitVecExpr length) implements HeapObject {
        int elementWords() {
            return type.equals("[D") ? 2 : 1;
        }
    }

    /** An array of references; its length is concrete. */
    record ReferenceArray(String type, List<Value> elements) implements HeapObject {
        ReferenceArray with(int index, Value value) {
            List<Value> updated = new ArrayList<>(elements);
            updated.set(index, value);
            return new ReferenceArray(type, updated);
        }
    }

    /** A library object, such as a {@code String}, whose contents are not tracked. */
    record Opaque(String type) implements HeapObject {}
}
