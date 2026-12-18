package io.github.bahaa.jsc;

import org.junit.jupiter.api.Test;

import java.math.BigInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ValueTest {

    private static final String SENTENCE = "It was a bright cold day in April, and the clocks were striking thirteen.";

    @Test
    void shouldThrowScriptExceptionIfValueAccessedAfterContextClosed() {
        final Value value;
        try (final var context = Context.create()) {
            value = context.eval("`%s`".formatted(SENTENCE));

            assertThat(value.isString())
                    .isTrue();
            assertThat(value.asString())
                    .isEqualTo(SENTENCE);
        }

        assertThatThrownBy(value::isString)
                .isInstanceOf(ScriptException.class);
    }

    @Test
    void shouldExtractString() {
        try (final var context = Context.create()) {
            final var value = context.eval("`%s`".formatted(SENTENCE));

            assertThat(value.isString())
                    .isTrue();
            assertThat(value.asString())
                    .isEqualTo(SENTENCE);
        }
    }

    @Test
    void shouldExtractBoolean() {
        try (final var context = Context.create()) {
            final var value = context.eval("1984 === 1900 + 84");
            assertThat(value.isBoolean())
                    .isTrue();
            assertThat(value.asBoolean())
                    .isTrue();
        }
    }

    @Test
    void shouldExtractWholeNumbersAcrossIntegerRanges() {
        try (final var context = Context.create()) {
            final var small = context.eval("42");
            assertThat(small.isNumber()).isTrue();
            assertThat(small.fitsInByte()).isTrue();
            assertThat(small.fitsInShort()).isTrue();
            assertThat(small.fitsInInt()).isTrue();
            assertThat(small.fitsInLong()).isTrue();
            assertThat(small.fitsInFloat()).isTrue();
            assertThat(small.fitsInDouble()).isTrue();
            assertThat(small.fitsInBigInteger()).isTrue();

            assertThat(small.asByte()).isEqualTo((byte) 42);
            assertThat(small.asShort()).isEqualTo((short) 42);
            assertThat(small.asInt()).isEqualTo(42);
            assertThat(small.asLong()).isEqualTo(42L);
            assertThat(small.asFloat()).isEqualTo(42.0f);
            assertThat(small.asDouble()).isEqualTo(42.0d);
            assertThat(small.asBigInteger()).isEqualTo(BigInteger.valueOf(42));

            // Exceeds byte (127), fits in short/int/long
            final var medium = context.eval("1000");
            assertThat(medium.fitsInByte()).isFalse();
            assertThat(medium.fitsInShort()).isTrue();
            assertThat(medium.asShort()).isEqualTo((short) 1000);
            assertThatThrownBy(medium::asByte).isInstanceOf(ArithmeticException.class);

            // Exceeds short (32767), fits in int/long
            final var intVal = context.eval("100000");
            assertThat(intVal.fitsInShort()).isFalse();
            assertThat(intVal.fitsInInt()).isTrue();
            assertThat(intVal.asInt()).isEqualTo(100_000);
            assertThatThrownBy(intVal::asShort).isInstanceOf(ArithmeticException.class);

            // Max safe integer (2^53 - 1): fits in long & double, but not int or float (precision loss in float32)
            final var maxSafe = context.eval("9007199254740991");
            assertThat(maxSafe.fitsInInt()).isFalse();
            assertThat(maxSafe.fitsInLong()).isTrue();
            assertThat(maxSafe.fitsInFloat()).isFalse();
            assertThat(maxSafe.fitsInDouble()).isTrue();
            assertThat(maxSafe.fitsInBigInteger()).isTrue();
            assertThat(maxSafe.asLong()).isEqualTo(9_007_199_254_740_991L);
            assertThatThrownBy(maxSafe::asInt).isInstanceOf(ArithmeticException.class);
            assertThatThrownBy(maxSafe::asFloat).isInstanceOf(ArithmeticException.class);
        }
    }

    @Test
    void shouldEnforceLosslessFloatAndDoubleConversions() {
        try (final var context = Context.create()) {
            // 0.5 is exact in binary float32 and float64
            final var exactHalf = context.eval("0.5");
            assertThat(exactHalf.fitsInInt()).isFalse();
            assertThat(exactHalf.fitsInLong()).isFalse();
            assertThat(exactHalf.fitsInBigInteger()).isFalse();
            assertThat(exactHalf.fitsInFloat()).isTrue();
            assertThat(exactHalf.fitsInDouble()).isTrue();
            assertThat(exactHalf.asFloat()).isEqualTo(0.5f);
            assertThat(exactHalf.asDouble()).isEqualTo(0.5d);
            assertThatThrownBy(exactHalf::asInt).isInstanceOf(ArithmeticException.class);
            assertThatThrownBy(exactHalf::asBigInteger).isInstanceOf(ArithmeticException.class);

            // 0.1 loses precision when narrowed from float64 to float32
            final var inexactFloat = context.eval("0.1");
            assertThat(inexactFloat.fitsInFloat()).isFalse();
            assertThat(inexactFloat.fitsInDouble()).isTrue();
            assertThat(inexactFloat.asDouble()).isEqualTo(0.1d);
            assertThatThrownBy(inexactFloat::asFloat).isInstanceOf(ArithmeticException.class);

            // 2^24 + 1 (16777217) is an exact int, but cannot be represented losslessly in float32
            final var floatPrecisionBoundary = context.eval("16777217");
            assertThat(floatPrecisionBoundary.fitsInInt()).isTrue();
            assertThat(floatPrecisionBoundary.fitsInFloat()).isFalse();
            assertThat(floatPrecisionBoundary.asInt()).isEqualTo(16_777_217);
            assertThatThrownBy(floatPrecisionBoundary::asFloat).isInstanceOf(ArithmeticException.class);

            // Large whole double above Long.MAX_VALUE (2^100) fits in BigInteger without saturating
            final var hugeDouble = context.eval("2 ** 100");
            assertThat(hugeDouble.fitsInLong()).isFalse();
            assertThat(hugeDouble.fitsInBigInteger()).isTrue();
            assertThat(hugeDouble.asBigInteger()).isEqualTo(BigInteger.TWO.pow(100));
            assertThatThrownBy(hugeDouble::asLong).isInstanceOf(ArithmeticException.class);
        }
    }

    @Test
    void shouldHandleSpecialFloatingPointValues() {
        try (final var context = Context.create()) {
            // Negative zero (-0.0) fits in float/double, but not integer types
            final var negZero = context.eval("-0.0");
            assertThat(negZero.isNumber()).isTrue();
            assertThat(negZero.fitsInInt()).isFalse();
            assertThat(negZero.fitsInLong()).isFalse();
            assertThat(negZero.fitsInBigInteger()).isFalse();
            assertThat(negZero.fitsInFloat()).isTrue();
            assertThat(negZero.fitsInDouble()).isTrue();
            assertThat(negZero.asDouble()).isEqualTo(-0.0d);
            assertThatThrownBy(negZero::asInt).isInstanceOf(ArithmeticException.class);

            // NaN and Infinity fit in float/double, but never in integer types
            final var nan = context.eval("NaN");
            assertThat(nan.fitsInInt()).isFalse();
            assertThat(nan.fitsInBigInteger()).isFalse();
            assertThat(nan.fitsInFloat()).isTrue();
            assertThat(nan.fitsInDouble()).isTrue();
            assertThat(nan.asDouble()).isNaN();

            final var inf = context.eval("Infinity");
            assertThat(inf.fitsInInt()).isFalse();
            assertThat(inf.fitsInFloat()).isTrue();
            assertThat(inf.fitsInDouble()).isTrue();
            assertThat(inf.asDouble()).isPositive().isInfinite();
        }
    }

    @Test
    void shouldHandleBigIntConversions() {
        try (final var context = Context.create()) {
            // 64-bit signed Long.MAX_VALUE as BigInt (exceeds JS Number MAX_SAFE_INTEGER)
            final var maxLongBigInt = context.eval("9223372036854775807n");
            assertThat(maxLongBigInt.isNumber()).isTrue();
            assertThat(maxLongBigInt.fitsInInt()).isFalse();
            assertThat(maxLongBigInt.fitsInLong()).isTrue();
            assertThat(maxLongBigInt.fitsInFloat()).isFalse();
            assertThat(maxLongBigInt.fitsInDouble()).isFalse();
            assertThat(maxLongBigInt.fitsInBigInteger()).isTrue();
            assertThat(maxLongBigInt.asLong()).isEqualTo(Long.MAX_VALUE);
            assertThat(maxLongBigInt.asBigInteger()).isEqualTo(BigInteger.valueOf(Long.MAX_VALUE));
            assertThatThrownBy(maxLongBigInt::asDouble).isInstanceOf(ArithmeticException.class);

            // Power of two BigInt (2^53) is lossless in both long and double
            final var exactPowerOfTwo = context.eval("9007199254740992n");
            assertThat(exactPowerOfTwo.fitsInLong()).isTrue();
            assertThat(exactPowerOfTwo.fitsInDouble()).isTrue();
            assertThat(exactPowerOfTwo.asLong()).isEqualTo(9_007_199_254_740_992L);
            assertThat(exactPowerOfTwo.asDouble()).isEqualTo(9_007_199_254_740_992.0d);

            // Arbitrary-precision BigInt beyond 64 bits
            final var hugeBigInt = context.eval("1234567890123456789012345678901234567890n");
            assertThat(hugeBigInt.fitsInLong()).isFalse();
            assertThat(hugeBigInt.fitsInBigInteger()).isTrue();
            assertThat(hugeBigInt.asBigInteger())
                    .isEqualTo(new BigInteger("1234567890123456789012345678901234567890"));
            assertThatThrownBy(hugeBigInt::asLong).isInstanceOf(ArithmeticException.class);
        }
    }

    @Test
    void shouldThrowClassCastExceptionForNonNumericValues() {
        try (final var context = Context.create()) {
            final var numericString = context.eval("'42'");
            assertThat(numericString.isNumber()).isFalse();
            assertThat(numericString.fitsInInt()).isFalse();
            assertThat(numericString.fitsInDouble()).isFalse();
            assertThat(numericString.fitsInBigInteger()).isFalse();

            assertThatThrownBy(numericString::asByte).isInstanceOf(ClassCastException.class);
            assertThatThrownBy(numericString::asShort).isInstanceOf(ClassCastException.class);
            assertThatThrownBy(numericString::asInt).isInstanceOf(ClassCastException.class);
            assertThatThrownBy(numericString::asLong).isInstanceOf(ClassCastException.class);
            assertThatThrownBy(numericString::asFloat).isInstanceOf(ClassCastException.class);
            assertThatThrownBy(numericString::asDouble).isInstanceOf(ClassCastException.class);
            assertThatThrownBy(numericString::asBigInteger).isInstanceOf(ClassCastException.class);
        }
    }
}
