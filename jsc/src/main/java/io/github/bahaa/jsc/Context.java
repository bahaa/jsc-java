package io.github.bahaa.jsc;

public interface Context extends AutoCloseable {

    static Context create() {
        return ContextImpl.create();
    }

    ContextGroup group();

    /**
     * Explicitly enters this context on the current thread. Must be paired with {@link #leave()}
     * in a {@code finally} block.
     */
    void enter();

    /**
     * Leaves this context on the current thread, decrementing the re-entrant entry depth.
     */
    void leave();

    default Value eval(final String source) {
        return eval(source, null);
    }

    Value eval(String source, String sourceName);

    void bind(String key, Proxy proxy);

    Value asValue(Object value);

    void close(boolean cancelIfExecuting);

    @Override
    default void close() {
        close(false);
    }
}
