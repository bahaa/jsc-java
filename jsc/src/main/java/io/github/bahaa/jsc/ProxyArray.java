package io.github.bahaa.jsc;

public non-sealed interface ProxyArray extends Proxy {

    long size();

    Referenceable get(long index);

    default void set(final long index, final Value value) {
        throw new UnsupportedOperationException("set() not supported on this ProxyArray");
    }

    default boolean remove(final long index) {
        throw new UnsupportedOperationException("remove() not supported on this ProxyArray");
    }
}
