package demo;

/** A fixed-size queue; shows the analysis of objects and of instance methods. */
public class RingBuffer {

    private static final int CAPACITY = 4;

    private final int[] items = new int[CAPACITY];
    private int head;
    private int size;

    public void add(int item) {
        if (size == CAPACITY) {
            throw new IllegalStateException("full");
        }
        items[(head + size) % CAPACITY] = item;
        size++;
    }

    public int remove() {
        if (size == 0) {
            throw new IllegalStateException("empty");
        }
        int item = items[head];
        head = (head + 1) % CAPACITY;
        size--;
        return item;
    }

    /** Bug: ignores that the queue may wrap around. */
    public int last() {
        return items[head + size - 1];
    }

    /** Drives the queue; finds the call sequence that breaks {@link #last()}. */
    public static int exercise(int removed, int added) {
        RingBuffer buffer = new RingBuffer();
        for (int i = 0; i < CAPACITY; i++) {
            buffer.add(i);
        }
        for (int i = 0; i < removed; i++) {
            buffer.remove();
        }
        for (int i = 0; i < added; i++) {
            buffer.add(i);
        }
        return buffer.last();
    }
}
