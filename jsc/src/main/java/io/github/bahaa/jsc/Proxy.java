package io.github.bahaa.jsc;

public sealed interface Proxy extends Referenceable
        permits ProxyArray, ProxyInstantiable, ProxyInvokable, ProxyObject {
}
