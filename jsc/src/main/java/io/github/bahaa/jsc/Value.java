package io.github.bahaa.jsc;

import java.math.BigInteger;

public non-sealed interface Value extends Referenceable {

    static Value asValue(final Object value) {
        return ValueImpl.asValue(value);
    }

    boolean isBoolean();

    boolean asBoolean();

    boolean isNumber();

    boolean fitsInByte();

    boolean fitsInShort();

    boolean fitsInInt();

    boolean fitsInLong();

    boolean fitsInFloat();

    boolean fitsInDouble();

    boolean fitsInBigInteger();

    BigInteger asBigInteger();

    byte asByte();

    short asShort();

    int asInt();

    long asLong();

    float asFloat();

    double asDouble();

    boolean isString();

    String asString();

    Object asObject();

    boolean isProxy();

    Proxy asProxy();
}
