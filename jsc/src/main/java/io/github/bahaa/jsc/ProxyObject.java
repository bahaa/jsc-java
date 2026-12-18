package io.github.bahaa.jsc;

public non-sealed interface ProxyObject extends Proxy {

    boolean hasProperty(String key);

    Referenceable getProperty(String key);

    void setProperty(String key, Value value);

    default boolean deleteProperty(final String key) {
        throw new UnsupportedOperationException("deleteProperty() not supported on this object");
    }

    Iterable<String> getPropertyNames();
}
