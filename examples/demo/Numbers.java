package demo;

/** Small arithmetic helpers with mistakes that are easy to overlook in a review. */
public final class Numbers {

    private Numbers() {}

    /** Bug: divides by zero for an empty array. */
    public static int average(int[] values) {
        int sum = 0;
        for (int value : values) {
            sum += value;
        }
        return sum / values.length;
    }

    /** Bug: the absolute value of Integer.MIN_VALUE is negative, and so is the bucket. */
    public static int bucket(int hash, int buckets) {
        if (buckets <= 0) {
            throw new IllegalArgumentException("buckets must be positive");
        }
        int bucket = Math.abs(hash) % buckets;
        assert bucket >= 0;
        return bucket;
    }

    /** Bug: a + b overflows for large sides, so valid triangles are rejected. */
    public static boolean isTriangle(int a, int b, int c) {
        if (a <= 0 || b <= 0 || c <= 0) {
            return false;
        }
        boolean result = a + b > c && b + c > a && a + c > b;
        assert result || !((long) a + b > c && (long) b + c > a && (long) a + c > b);
        return result;
    }

    /** Correct, and proven to be so for every input. */
    public static int clamp(int value, int low, int high) {
        if (low > high) {
            throw new IllegalArgumentException("low > high");
        }
        int result = Math.max(low, Math.min(value, high));
        assert low <= result && result <= high;
        assert result == value || value < low || value > high;
        return result;
    }
}
