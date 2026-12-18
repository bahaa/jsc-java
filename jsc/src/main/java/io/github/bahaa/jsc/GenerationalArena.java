package io.github.bahaa.jsc;

import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

class GenerationalArena<T> {

    /**
     * See jdk.internal.util.ArraysSupport.SOFT_MAX_ARRAY_LENGTH
     */
    private static final int SOFT_MAX_ARRAY_LENGTH = Integer.MAX_VALUE - 8;

    private final Lock lock = new ReentrantLock();

    private Object[] values;
    private int[] generations;
    private int[] nextFree;
    private int freeHead = -1;
    private int used;
    private int size;

    public GenerationalArena() {
        this(16);
    }

    public GenerationalArena(final int initialCapacity) {
        final var capacity = Math.clamp(initialCapacity, 1, SOFT_MAX_ARRAY_LENGTH);
        this.values = new Object[capacity];
        this.generations = new int[capacity];
        // avoid zero in handle values as 0 is considered NULL in C code
        Arrays.fill(this.generations, 1);
        this.nextFree = new int[capacity];
    }

    public long put(final T value) {
        Objects.requireNonNull(value);

        this.lock.lock();
        try {
            final int idx;
            if (this.freeHead != -1) {
                idx = this.freeHead;              // reuse a freed slot
                this.freeHead = this.nextFree[idx];
            } else {
                if (this.used == this.values.length) grow();
                idx = this.used++;                // take a fresh slot
            }
            this.values[idx] = value;
            this.size++;
            return pack(idx, this.generations[idx]);
        } finally {
            this.lock.unlock();
        }
    }

    @SuppressWarnings("unchecked")
    public T remove(final long handle) {
        this.lock.lock();
        try {
            if (!contains(handle)) {
                return null;
            }

            final var idx = indexOf(handle);
            final var old = (T) this.values[idx];

            this.values[idx] = null;
            final var gen = this.generations[idx] + 1;
            this.generations[idx] = gen == 0 ? 1 : gen;
            this.nextFree[idx] = this.freeHead;
            this.freeHead = idx;
            this.size--;
            return old;
        } finally {
            this.lock.unlock();
        }
    }

    @SuppressWarnings("unchecked")
    public T get(final long handle) {
        this.lock.lock();
        try {
            return contains(handle) ? (T) this.values[indexOf(handle)] : null;
        } finally {
            this.lock.unlock();
        }
    }

    public boolean contains(final long handle) {
        if (handle == 0) {
            return false;
        }

        this.lock.lock();
        try {
            final var i = indexOf(handle);
            return i >= 0 && i < this.used
                    && this.generations[i] == generationOf(handle)
                    && this.values[i] != null;
        } finally {
            this.lock.unlock();
        }
    }

    public int size() {
        this.lock.lock();
        try {
            return this.size;
        } finally {
            this.lock.unlock();
        }
    }

    public boolean isEmpty() {
        return this.size() == 0;
    }

    public void clear() {
        for (var i = 0; i < this.used; i++) {
            if (this.values[i] != null) {
                this.values[i] = null;
                final var nextGen = this.generations[i] + 1;
                this.generations[i] = (nextGen == 0) ? 1 : nextGen;
            }
        }
        this.freeHead = -1;
        this.used = 0;
        this.size = 0;
    }

    private long pack(final int index, final int generation) {
        return ((long) generation << 32) | (index & 0xFFFFFFFFL);
    }

    private int indexOf(final long handle) {
        return (int) handle;
    }

    private int generationOf(final long handle) {
        return (int) (handle >>> 32);
    }

    private void grow() {
        final var currentCapacity = this.values.length;
        if (currentCapacity >= SOFT_MAX_ARRAY_LENGTH) {
            throw new IllegalStateException("Arena is full");
        }
        final var updatedCapacity = (currentCapacity > SOFT_MAX_ARRAY_LENGTH / 2) ? SOFT_MAX_ARRAY_LENGTH : this.values.length * 2;
        this.values = Arrays.copyOf(this.values, updatedCapacity);
        this.generations = Arrays.copyOf(this.generations, updatedCapacity);
        Arrays.fill(this.generations, currentCapacity, updatedCapacity, 1);
        this.nextFree = Arrays.copyOf(this.nextFree, updatedCapacity);
    }
}
