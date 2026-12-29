package demo;

/** Sorting and searching. */
public final class Sorting {

    private Sorting() {}

    /** Correct for all arrays up to the length bound. */
    public static int[] insertionSort(int[] values) {
        int[] result = values.clone();
        for (int i = 1; i < result.length; i++) {
            int value = result[i];
            int j = i - 1;
            while (j >= 0 && result[j] > value) {
                result[j + 1] = result[j];
                j--;
            }
            result[j + 1] = value;
        }
        for (int i = 1; i < result.length; i++) {
            assert result[i - 1] <= result[i];
        }
        return result;
    }

    /** Bug: {@code high} starts one past the end, so large keys read outside the array. */
    public static int binarySearch(int[] sorted, int key) {
        int low = 0;
        int high = sorted.length;
        while (low <= high) {
            int middle = (low + high) >>> 1;
            if (sorted[middle] == key) {
                return middle;
            } else if (sorted[middle] < key) {
                low = middle + 1;
            } else {
                high = middle - 1;
            }
        }
        return -1;
    }
}
