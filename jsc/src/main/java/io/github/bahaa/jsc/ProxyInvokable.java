package io.github.bahaa.jsc;

@FunctionalInterface
public non-sealed interface ProxyInvokable extends Proxy {

    Referenceable invoke(Value... arguments);
}
