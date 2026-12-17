package dev.muse.plus;

import java.util.ArrayList;
import java.util.List;

/**
 * Bounded per-consumer queues between the capture thread and slow consumers (AIRI v3.2 subscription pattern,
 * research Phase 3: VAD 1 s, YAMNet 2 s, ASR 8.5 s). The producer never waits: a full channel drops its oldest item
 * and counts the drop, so a slow SenseVoice decode can never stall capture, VAD or YAMNet, and memory stays bounded
 * by the sum of the channel capacities.
 *
 * Items must be treated as read-only after publishing; channels hold references, never copies of PCM arrays.
 */
final class AudioFanout<T> {
    interface Sink<T> { void accept(T item, long atMs); }

    static final class Channel<T> {
        private final String name;
        private final int capacity;
        private final Object[] items;
        private final long[] at;
        private int head, size, dropped;
        private long published, drained;

        Channel(String name, int capacity) {
            if (capacity < 1) throw new IllegalArgumentException("capacity");
            this.name = name;
            this.capacity = capacity;
            this.items = new Object[capacity];
            this.at = new long[capacity];
        }

        String name() { return name; }
        int capacity() { return capacity; }

        synchronized void clear() {
            java.util.Arrays.fill(items, null);
            head = size = 0;
        }

        synchronized int drain(Sink<T> sink) {
            int n = 0;
            while (size > 0) {
                @SuppressWarnings("unchecked") T item = (T) items[head];
                long when = at[head];
                items[head] = null;
                head = (head + 1) % capacity;
                size--;
                drained++;
                n++;
                if (sink != null) sink.accept(item, when);
            }
            return n;
        }

        synchronized T poll() {
            if (size == 0) return null;
            @SuppressWarnings("unchecked") T item = (T) items[head];
            items[head] = null;
            head = (head + 1) % capacity;
            size--;
            drained++;
            return item;
        }

        synchronized int depth() { return size; }
        synchronized int dropped() { return dropped; }
        synchronized long published() { return published; }
        synchronized long drained() { return drained; }
    }

    private final List<Channel<T>> channels = new ArrayList<>();

    /** Creates (or returns) a consumer channel. Call before publishing. */
    synchronized Channel<T> channel(String name, int capacity) {
        for (Channel<T> c : channels) if (c.name.equals(name)) return c;
        Channel<T> created = new Channel<>(name, capacity);
        channels.add(created);
        return created;
    }

    synchronized Channel<T> channel(String name) {
        for (Channel<T> c : channels) if (c.name.equals(name)) return c;
        return null;
    }

    /** Non-blocking broadcast; a full channel drops its oldest item. */
    void publish(T item, long atMs) {
        List<Channel<T>> snapshot;
        synchronized (this) { snapshot = new ArrayList<>(channels); }
        for (Channel<T> c : snapshot) offer(c, item, atMs);
    }

    /** Offers one item to one channel (for per-consumer payloads such as ASR phrases: no broadcast copy). */
    static <T> void offer(Channel<T> c, T item, long atMs) {
        synchronized (c) {
            if (c.size == c.capacity) {
                c.items[c.head] = null;
                c.head = (c.head + 1) % c.capacity;
                c.size--;
                c.dropped++;
            }
            int tail = (c.head + c.size) % c.capacity;
            c.items[tail] = item;
            c.at[tail] = atMs;
            c.size++;
            c.published++;
        }
    }

    synchronized void clear() { for (Channel<T> c : channels) c.clear(); }

    synchronized int dropped() {
        int total = 0;
        for (Channel<T> c : channels) total += c.dropped();
        return total;
    }
}
