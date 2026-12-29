package symprobe.replay;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonPrimitive;
import java.lang.reflect.Array;
import org.objectweb.asm.Type;

/** Converts primitives and primitive arrays to JSON and back. */
final class ValueCodec {

    private ValueCodec() {}

    static JsonElement encode(Object value) {
        if (value == null) {
            return JsonNull.INSTANCE;
        } else if (value instanceof Boolean b) {
            return new JsonPrimitive(b);
        } else if (value instanceof Character c) {
            return new JsonPrimitive((int) c);
        } else if (value instanceof Number n) {
            return new JsonPrimitive(n);
        }
        JsonArray array = new JsonArray();
        for (int i = 0; i < Array.getLength(value); i++) {
            array.add(encode(Array.get(value, i)));
        }
        return array;
    }

    static Object decode(JsonElement json, Type type) {
        if (json.isJsonNull()) {
            return null;
        }
        return switch (type.getSort()) {
            case Type.BOOLEAN -> json.getAsBoolean();
            case Type.BYTE -> json.getAsByte();
            case Type.CHAR -> (char) json.getAsInt();
            case Type.SHORT -> json.getAsShort();
            case Type.INT -> json.getAsInt();
            case Type.LONG -> json.getAsLong();
            case Type.ARRAY -> {
                Type element = type.getElementType();
                JsonArray values = json.getAsJsonArray();
                Object array = Array.newInstance(primitiveClass(element), values.size());
                for (int i = 0; i < values.size(); i++) {
                    Array.set(array, i, decode(values.get(i), element));
                }
                yield array;
            }
            default -> throw new IllegalArgumentException("cannot decode " + type);
        };
    }

    /** Whether values of the type can be transferred. */
    static boolean supports(Type type) {
        int sort = type.getSort() == Type.ARRAY && type.getDimensions() == 1
                ? type.getElementType().getSort() : type.getSort();
        return sort >= Type.BOOLEAN && sort <= Type.LONG && sort != Type.FLOAT;
    }

    private static Class<?> primitiveClass(Type type) {
        return switch (type.getSort()) {
            case Type.BOOLEAN -> boolean.class;
            case Type.BYTE -> byte.class;
            case Type.CHAR -> char.class;
            case Type.SHORT -> short.class;
            case Type.INT -> int.class;
            case Type.LONG -> long.class;
            default -> throw new IllegalArgumentException("not an integral type: " + type);
        };
    }
}
