package io.github.bahaa.jsc;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

import static io.github.bahaa.jsc.ffm.javascript_h.*;

class ValueImpl extends NativeObject implements Value {

    // https://developer.mozilla.org/en-US/docs/Web/JavaScript/Reference/Global_Objects/Number/MAX_SAFE_INTEGER
    static final long MAX_SAFE_INTEGER = 9_007_199_254_740_991L;
    static final long MIN_SAFE_INTEGER = -9_007_199_254_740_991L;
    private static final long NEGATIVE_ZERO_BITS = Double.doubleToRawLongBits(-0.0d);

    private final ContextImpl context;
    private final MemorySegment pointer;
    private final boolean protectedValue;


    private ValueImpl(final Context context, final MemorySegment pointer) {
        this.context = (ContextImpl) context;
        this.pointer = pointer;

        final var type = JSValueGetType(((ContextImpl) context).pointer(), pointer);
        final var needsProtect = type == kJSTypeObject()
                || type == kJSTypeString()
                || type == kJSTypeBigInt()
                || type == kJSTypeSymbol();

        if (needsProtect) {
            JSValueProtect(((ContextImpl) context).pointer(), pointer);
        }
        this.protectedValue = needsProtect;
        super(pointer);
    }

    @Override
    public Object asObject() {
        final var ctx = context();
        final var type = JSValueGetType(ctx, this.pointer);

        if (type == kJSTypeUndefined() || type == kJSTypeNull()) {
            return null;
        }
        if (type == kJSTypeBoolean()) {
            return JSValueToBoolean(ctx, this.pointer);
        }
        if (type == kJSTypeString()) {
            return asString();
        }
        if (type == kJSTypeNumber()) {
            final var d = readRawDouble();
            if (isExactWholeDouble(d)) {
                if (d >= Integer.MIN_VALUE && d <= Integer.MAX_VALUE) {
                    return (int) d;
                }
                if (d >= MIN_SAFE_INTEGER && d <= MAX_SAFE_INTEGER) {
                    return (long) d;
                }
            }
            return d;
        }
        if (type == kJSTypeBigInt()) {
            final var bi = readBigInt()
                    .orElseThrow(() -> new ArithmeticException("Failed to convert BigInt to BigInteger"));
            if (bi.bitLength() <= 31) {
                return bi.intValue();
            }
            if (bi.bitLength() <= 63) {
                return bi.longValue();
            }
            return bi;
        }
        if (type == kJSTypeObject() && isProxy()) {
            final var proxy = asProxy();
            return proxy instanceof final Proxies.HostObjectWrapper<?> wrapper
                    ? wrapper.unwrap()
                    : proxy;
        }

        // TODO: convert plain JS Arrays to List<Object> or JS Objects to Map<String, Object>
        return this;
    }


    @Override
    public boolean isProxy() {
        return ProxyFactory.isProxy(this.context(), this.pointer);
    }

    @Override
    public Proxy asProxy() {
        return ProxyFactory.getProxy(this.context(), this.pointer);
    }

    public static Value from(final Context context, final MemorySegment pointer) {
        return new ValueImpl(context, pointer);
    }

    @Override
    public boolean isBoolean() {
        return JSValueIsBoolean(context(), this.pointer);
    }

    @Override
    public boolean asBoolean() {
        return JSValueToBoolean(context(), this.pointer);
    }

    @Override
    public boolean isNumber() {
        final var type = JSValueGetType(this.context.pointer(), pointer());
        return type == kJSTypeNumber() || type == kJSTypeBigInt();
    }

    @Override
    public boolean fitsInByte() {
        return fitsInInt() && asInt() >= Byte.MIN_VALUE && asInt() <= Byte.MAX_VALUE;
    }

    @Override
    public boolean fitsInShort() {
        return fitsInInt() && asInt() >= Short.MIN_VALUE && asInt() <= Short.MAX_VALUE;
    }

    @Override
    public boolean fitsInInt() {
        final var type = JSValueGetType(this.context.pointer(), pointer());

        if (type == kJSTypeNumber()) {
            final var d = readRawDouble();
            return isExactWholeDouble(d)
                    && d >= Integer.MIN_VALUE
                    && d <= Integer.MAX_VALUE;
        }

        if (type == kJSTypeBigInt()) {
            return readBigInt()
                    .map(bi -> bi.bitLength() <= 31) // Fits in signed 32-bit int
                    .orElse(false);
        }

        return false;
    }

    @Override
    public boolean fitsInLong() {
        final var type = JSValueGetType(this.context.pointer(), pointer());

        if (type == kJSTypeNumber()) {
            final var d = readRawDouble();
            return isExactWholeDouble(d)
                    && d >= MIN_SAFE_INTEGER
                    && d <= MAX_SAFE_INTEGER;
        }

        if (type == kJSTypeBigInt()) {
            return readBigInt()
                    .map(bi -> bi.bitLength() <= 63) // Fits in signed 64-bit long
                    .orElse(false);
        }

        return false;
    }

    @Override
    public boolean fitsInFloat() {
        final var type = JSValueGetType(this.context.pointer(), pointer());

        if (type == kJSTypeNumber()) {
            final var d = readRawDouble();
            if (Double.isNaN(d) || Double.isInfinite(d)) {
                return true;
            }
            final float f = (float) d;
            // Exact round-trip bit equality guarantees no precision loss and preserves -0.0 vs +0.0
            return Double.doubleToRawLongBits(f) == Double.doubleToRawLongBits(d);
        }

        if (type == kJSTypeBigInt()) {
            return readBigInt().map(bi -> {
                final var f = bi.floatValue();
                return Float.isFinite(f) && BigDecimal.valueOf(f).toBigIntegerExact().equals(bi);
            }).orElse(false);
        }

        return false;
    }

    @Override
    public boolean fitsInDouble() {
        final var type = JSValueGetType(this.context.pointer(), pointer());

        if (type == kJSTypeNumber()) {
            return true;
        }

        if (type == kJSTypeBigInt()) {
            return readBigInt().map(bi -> {
                final double d = bi.doubleValue();
                return Double.isFinite(d) && BigDecimal.valueOf(d).toBigIntegerExact().equals(bi);
            }).orElse(false);
        }

        return false;
    }

    @Override
    public boolean fitsInBigInteger() {
        final var type = JSValueGetType(this.context.pointer(), pointer());

        if (type == kJSTypeBigInt()) {
            return true;
        }

        if (type == kJSTypeNumber()) {
            return isExactWholeDouble(readRawDouble());
        }

        return false;
    }

    @Override
    public BigInteger asBigInteger() {
        ensureNumber("BigInteger");
        final var type = JSValueGetType(this.context.pointer(), pointer());

        if (type == kJSTypeBigInt()) {
            return readBigInt()
                    .orElseThrow(() -> new ArithmeticException("Failed to convert BigInt to BigInteger"));
        }

        final var d = readRawDouble();
        if (!isExactWholeDouble(d)) {
            throw new ArithmeticException("JS number is not an exact whole integer: " + d);
        }

        // Convert via BigDecimal(double) rather than casting to long, which would saturate at Long.MAX_VALUE
        // for large exact whole doubles (e.g., 1e20 or 2**100).
        return new BigDecimal(d).toBigIntegerExact();
    }

    @Override
    public byte asByte() {
        ensureNumber("byte");
        if (!fitsInByte()) {
            throw new ArithmeticException("JS value does not fit in byte: " + asString());
        }
        return (byte) asInt();
    }

    @Override
    public short asShort() {
        ensureNumber("short");
        if (!fitsInShort()) {
            throw new ArithmeticException("JS value does not fit in short: " + asString());
        }
        return (short) asInt();
    }

    @Override
    public int asInt() {
        ensureNumber("int");
        final int type = JSValueGetType(this.context.pointer(), pointer());

        if (type == kJSTypeBigInt()) {
            return readBigInt()
                    .filter(bi -> bi.bitLength() <= 31)
                    .map(BigInteger::intValue)
                    .orElseThrow(() -> new ArithmeticException("BigInt value does not fit in int: " + asString()));
        }

        final double d = readRawDouble();
        if (!isExactWholeDouble(d) || d < Integer.MIN_VALUE || d > Integer.MAX_VALUE) {
            throw new ArithmeticException("JS number does not fit in int: " + d);
        }
        return (int) d;
    }

    @Override
    public long asLong() {
        ensureNumber("long");
        final int type = JSValueGetType(this.context.pointer(), pointer());

        if (type == kJSTypeBigInt()) {
            return readBigInt()
                    .filter(bi -> bi.bitLength() <= 63)
                    .map(BigInteger::longValue)
                    .orElseThrow(() -> new ArithmeticException("BigInt value does not fit in long: " + asString()));
        }

        final double d = readRawDouble();
        if (!isExactWholeDouble(d) || d < MIN_SAFE_INTEGER || d > MAX_SAFE_INTEGER) {
            throw new ArithmeticException("JS number does not fit losslessly in long: " + d);
        }
        return (long) d;
    }

    @Override
    public float asFloat() {
        ensureNumber("float");
        if (!fitsInFloat()) {
            throw new ArithmeticException("JS number does not fit losslessly in float: " + asString());
        }

        final int type = JSValueGetType(this.context.pointer(), pointer());
        if (type == kJSTypeBigInt()) {
            return readBigInt()
                    .map(BigInteger::floatValue)
                    .orElseThrow(() -> new ArithmeticException("BigInt value does not fit in float: " + asString()));
        }

        return (float) readRawDouble();
    }

    @Override
    public double asDouble() {
        ensureNumber("double");
        if (!fitsInDouble()) {
            throw new ArithmeticException("JS value does not fit losslessly in double: " + asString());
        }

        final int type = JSValueGetType(this.context.pointer(), pointer());
        if (type == kJSTypeBigInt()) {
            return readBigInt()
                    .map(BigInteger::doubleValue)
                    .orElseThrow(() -> new ArithmeticException("BigInt value does not fit in double: " + asString()));
        }

        return readRawDouble();
    }

    @Override
    public boolean isString() {
        return JSValueIsString(context(), this.pointer);
    }

    @Override
    public String asString() {
        try (final var arena = Arena.ofConfined()) {
            final var exceptionOut = arena.allocate(C_POINTER);
            final var strRef = JSValueToStringCopy(this.context.pointer(), this.pointer(), exceptionOut);

            this.context.checkException(exceptionOut);

            if (strRef.equals(MemorySegment.NULL)) {
                throw new ScriptException("Failed to convert JSValue to String");
            }

            try {
                final var maxBytes = JSStringGetMaximumUTF8CStringSize(strRef);
                final var buffer = arena.allocate(maxBytes);
                JSStringGetUTF8CString(strRef, buffer, maxBytes);
                return buffer.getString(0, StandardCharsets.UTF_8);
            } finally {
                JSStringRelease(strRef);
            }
        }
    }

    @Override
    protected ObjectCleaner cleaner() {
        return this.protectedValue ? new Cleaner(super.pointer(), this.context) : null;
    }

    private static class Cleaner extends ObjectCleaner {
        private final ContextImpl context;

        protected Cleaner(final MemorySegment pointer, final ContextImpl context) {
            super(pointer);
            this.context = context;
        }

        @Override
        protected void clean(final MemorySegment pointer) {
            this.context.unprotectValue(pointer);
        }
    }

    @SuppressWarnings("resource")
    static Value asValue(final Object value) {
        return ContextImpl.current().asValue(value);
    }

    public MemorySegment context() {
        return ((ContextImpl) this.context).pointer();
    }

    public MemorySegment pointer() {
        return this.pointer;
    }

    private static boolean isExactWholeDouble(final double d) {
        return Double.isFinite(d)
                && Math.rint(d) == d
                && Double.doubleToRawLongBits(d) != NEGATIVE_ZERO_BITS;
    }

    private double readRawDouble() {
        try (final var arena = Arena.ofConfined()) {
            final var exceptionOut = arena.allocate(C_POINTER);
            final double d = JSValueToNumber(this.context.pointer(), pointer(), exceptionOut);
            this.context.checkException(exceptionOut);
            return d;
        }
    }

    private Optional<BigInteger> readBigInt() {
        try (final var arena = Arena.ofConfined()) {
            final var exceptionOut = arena.allocate(C_POINTER);
            final var strRef = JSValueToStringCopy(this.context.pointer(), pointer(), exceptionOut);
            this.context.checkException(exceptionOut);
            if (strRef.equals(MemorySegment.NULL)) {
                return Optional.empty();
            }
            try (final var jsStr = JsString.from(strRef)) {
                return Optional.of(new BigInteger(jsStr.asString()));
            }
        }
    }

    private void ensureNumber(final String targetType) {
        if (!isNumber()) {
            throw new ClassCastException(
                    "Cannot convert non-numeric JS value (%s) to %s".formatted(asString(), targetType));
        }
    }
}
