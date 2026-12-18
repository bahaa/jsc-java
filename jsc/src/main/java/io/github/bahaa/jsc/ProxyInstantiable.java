package io.github.bahaa.jsc;

@FunctionalInterface
public non-sealed interface ProxyInstantiable extends Proxy {
    Referenceable newInstance(Value... arguments);
}
