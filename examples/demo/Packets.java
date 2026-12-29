package demo;

/** Parser for a binary format: type (1 byte), length (1 byte), payload. */
public final class Packets {

    /** Thrown for malformed input; callers are prepared for this. */
    public static class FormatException extends Exception {
        private static final long serialVersionUID = 1L;

        public FormatException(String message) {
            super(message);
        }
    }

    private static final int TYPE_SUM = 1;
    private static final int TYPE_SKIP = 2;

    private Packets() {}

    /**
     * Bug: bytes are signed in Java. A length above 127 becomes negative, passes the length check
     * and moves the position backwards.
     */
    public static int parse(byte[] data) throws FormatException {
        int position = 0;
        int sum = 0;
        while (position < data.length) {
            if (data.length - position < 2) {
                throw new FormatException("truncated header");
            }
            int type = data[position];
            int length = data[position + 1];
            position += 2;
            if (length > data.length - position) {
                throw new FormatException("payload of " + length + " bytes is truncated");
            }
            switch (type) {
                case TYPE_SUM:
                    for (int i = 0; i < length; i++) {
                        sum += data[position + i];
                    }
                    break;
                case TYPE_SKIP:
                    break;
                default:
                    throw new FormatException("unknown type " + type);
            }
            position += length;
        }
        return sum;
    }
}
