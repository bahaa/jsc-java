package io.github.bahaa.jsc;

public interface ContextGroup extends AutoCloseable {

    static ContextGroup create() {
        return ContextGroupImpl.create();
    }

    /**
     * Explicitly enters this context on the current thread. Must be paired with {@link #leave()}
     * in a {@code finally} block.
     */
    void enter();

    /**
     * Leaves this context on the current thread, decrementing the re-entrant entry depth.
     */
    void leave();

    @Override
    void close();
}
