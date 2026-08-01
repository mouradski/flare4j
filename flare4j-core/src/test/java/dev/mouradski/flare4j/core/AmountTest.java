package dev.mouradski.flare4j.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.math.BigInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AmountTest {

    @Test
    @DisplayName("1 FLR is 10^18 wei, both ways")
    void oneNativeUnit() {
        BigInteger oneInWei = new BigInteger("1000000000000000000");
        assertEquals(oneInWei, Amount.toWei(new BigDecimal("1")));
        assertEquals(0, Amount.fromWei(oneInWei).compareTo(BigDecimal.ONE));
    }

    @Test
    @DisplayName("wei conversion keeps every digit of a large balance")
    void noPrecisionLoss() {
        // A value that would already be mangled by a double.
        BigInteger wei = new BigInteger("123456789123456789123456789");
        BigDecimal asNative = Amount.fromWei(wei);
        assertEquals(new BigDecimal("123456789.123456789123456789"), asNative);
        assertEquals(wei, Amount.toWei(asNative));
    }

    @Test
    @DisplayName("a fractional wei amount is rejected rather than silently rounded")
    void fractionalWeiRejected() {
        BigDecimal tooPrecise = new BigDecimal("0.0000000000000000001"); // 19 decimals
        assertThrows(ArithmeticException.class, () -> Amount.toWei(tooPrecise));
    }

    @Test
    @DisplayName("scaled() applies the decimals a feed declares")
    void scaledAppliesFeedDecimals() {
        // Shape of an FTSO feed answer: raw value plus a decimals field.
        assertEquals(new BigDecimal("12.34567"), Amount.scaled(BigInteger.valueOf(1_234_567), 5));
        assertEquals(new BigDecimal("0.02134"), Amount.scaled(BigInteger.valueOf(2_134), 5));
    }

    @Test
    @DisplayName("scaled() supports negative decimals for very large values")
    void scaledSupportsNegativeDecimals() {
        BigDecimal scaled = Amount.scaled(BigInteger.valueOf(123), -7);
        // movePointLeft clamps the scale at zero, so the result is a plain integer-valued
        // BigDecimal rather than an exponent-carrying one.
        assertEquals(new BigDecimal("1230000000"), scaled);
        assertEquals(0, scaled.scale());
    }

    @Test
    @DisplayName("null inputs fail with a flare4j error, not a NullPointerException")
    void nullsRejected() {
        assertThrows(Flare4jException.class, () -> Amount.toWei(null));
        assertThrows(Flare4jException.class, () -> Amount.fromWei(null));
        assertThrows(Flare4jException.class, () -> Amount.scaled(null, 5));
    }
}
