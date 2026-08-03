package dev.mouradski.flare4j.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.math.BigInteger;
import java.util.Arrays;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.web3j.crypto.Credentials;
import org.web3j.crypto.ECKeyPair;
import org.web3j.crypto.Keys;
import org.web3j.crypto.RawTransaction;
import org.web3j.crypto.SignedRawTransaction;
import org.web3j.crypto.TransactionDecoder;
import org.web3j.crypto.transaction.type.Transaction1559;
import org.web3j.utils.Numeric;

/**
 * The signing layer, exercised entirely offline.
 *
 * <p>Every key here is generated in-process and thrown away. Nothing is committed, nothing is read
 * from the environment, and no transaction reaches a network.
 */
class SigningTest {

    private static final long COSTON2 = 114L;

    private static Credentials ephemeral() {
        try {
            ECKeyPair pair = Keys.createEcKeyPair();
            return Credentials.create(pair);
        } catch (Exception e) {
            throw new IllegalStateException("could not generate a throwaway key", e);
        }
    }

    private static RawTransaction sampleTransaction(long chainId) {
        return RawTransaction.createTransaction(
                chainId,
                BigInteger.ZERO, // nonce
                BigInteger.valueOf(21_000), // gas limit
                "0x000000000000000000000000000000000000dEaD",
                BigInteger.valueOf(1), // value
                "0x",
                BigInteger.valueOf(1_000_000_000L), // maxPriorityFeePerGas
                BigInteger.valueOf(2_000_000_000L)); // maxFeePerGas
    }

    @Test
    @DisplayName("a signature recovers to the signer's own address")
    void signatureRecoversToSigner() throws Exception {
        // The real proof that signing is correct: decode the signed RLP and recover the sender.
        // If the encoding, the chain id or the hashing were wrong, this would recover someone else.
        Credentials credentials = ephemeral();
        FlareSigner signer = CredentialsSigner.of(credentials);

        byte[] signed = signer.sign(sampleTransaction(COSTON2), COSTON2);
        SignedRawTransaction decoded = (SignedRawTransaction) TransactionDecoder.decode(Numeric.toHexString(signed));

        assertEquals(signer.address().toLowerCase(), decoded.getFrom().toLowerCase());
    }

    @Test
    @DisplayName("the chain id travels inside the signature, so it cannot be replayed elsewhere")
    void chainIdIsBoundIntoTheSignature() throws Exception {
        // Signing for Coston2 and broadcasting to Flare must not work. The chain id is part of what
        // gets signed, so the two signatures differ for otherwise identical transactions.
        Credentials credentials = ephemeral();
        FlareSigner signer = CredentialsSigner.of(credentials);

        byte[] forCoston2 = signer.sign(sampleTransaction(COSTON2), COSTON2);
        byte[] forFlare = signer.sign(sampleTransaction(14L), 14L);

        assertFalse(Arrays.equals(forCoston2, forFlare), "the same transaction on two networks must sign differently");

        SignedRawTransaction decoded =
                (SignedRawTransaction) TransactionDecoder.decode(Numeric.toHexString(forCoston2));
        // Read it from the transaction body, not from SignedRawTransaction.getChainId(), which
        // derives it from the legacy EIP-155 v value and is therefore null for a type 2
        // transaction. That null is correct behaviour, not a bug to work around.
        Transaction1559 body = (Transaction1559) decoded.getTransaction();
        assertEquals(COSTON2, body.getChainId());
    }

    @Test
    @DisplayName("two different keys produce two different signatures and two different senders")
    void distinctKeysDistinctSenders() {
        FlareSigner a = CredentialsSigner.of(ephemeral());
        FlareSigner b = CredentialsSigner.of(ephemeral());
        assertNotEquals(a.address(), b.address());

        byte[] signedA = a.sign(sampleTransaction(COSTON2), COSTON2);
        byte[] signedB = b.sign(sampleTransaction(COSTON2), COSTON2);
        assertFalse(Arrays.equals(signedA, signedB));
    }

    @Test
    @DisplayName("no API accepts key material, and none ever should")
    void noApiTakesAKey() {
        // Pins the central design decision of FLARE-49. The first version applied two disjoint
        // half-checks — a name heuristic to one class and a parameter check to the other — so three
        // plausible key-intake APIs passed it. Both checks now apply to both types.
        for (Class<?> type : new Class<?>[] {FlareSigner.class, CredentialsSigner.class}) {
            for (Method m : type.getDeclaredMethods()) {
                if (m.isSynthetic()) {
                    continue;
                }
                String name = m.getName().toLowerCase();
                boolean suspiciousName = name.contains("privatekey")
                        || name.contains("fromkey")
                        || name.contains("withkey")
                        || name.contains("secret")
                        || name.contains("seed")
                        || name.contains("mnemonic")
                        || name.contains("keystore");
                assertFalse(suspiciousName, type.getSimpleName() + "." + m.getName() + " is named like key intake");

                for (Class<?> parameter : m.getParameterTypes()) {
                    boolean couldCarryAKey = parameter == String.class
                            || parameter == char[].class
                            || parameter == byte[].class
                            || parameter == BigInteger.class;
                    assertFalse(
                            couldCarryAKey,
                            type.getSimpleName() + "." + m.getName() + " takes a " + parameter.getSimpleName()
                                    + ", which is how key material would sneak in");
                }
            }
        }
    }

    @Test
    @DisplayName("printing a signer does not print anything secret, in any representation")
    void toStringSaysNothingSecret() {
        // The first version of this test only checked the HEX form — and a BigInteger concatenated
        // into a String renders in DECIMAL. So the single most likely way a leak gets introduced,
        // someone "improving" toString by appending the key, would have passed it untouched.
        Credentials credentials = ephemeral();
        FlareSigner signer = CredentialsSigner.of(credentials);
        String printed = signer.toString().toLowerCase();

        assertTrue(printed.contains(signer.address().toLowerCase()));

        BigInteger key = credentials.getEcKeyPair().getPrivateKey();
        assertFalse(printed.contains(Numeric.toHexStringNoPrefix(key).toLowerCase()), "hex form leaked");
        assertFalse(printed.contains(Numeric.toHexString(key.toByteArray()).toLowerCase()), "0x form leaked");
        assertFalse(printed.contains(key.toString()), "decimal form leaked");
        assertFalse(printed.contains(key.toString(16).toLowerCase()), "base-16 form leaked");
    }

    @Test
    @DisplayName("an unsigned call states its value in the open")
    void unsignedCallIsExplicitAboutValue() {
        UnsignedCall free = UnsignedCall.of("0x000000000000000000000000000000000000dEaD", new byte[] {1, 2, 3});
        assertFalse(free.carriesValue());
        assertEquals(BigInteger.ZERO, free.valueWei());

        UnsignedCall paying =
                UnsignedCall.transfer("0x000000000000000000000000000000000000dEaD", BigInteger.valueOf(5));
        assertTrue(paying.carriesValue());
        assertTrue(paying.toString().contains("5 wei"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "0x", "0xnothex", "0x1234", "000000000000000000000000000000000000dEaD"})
    @DisplayName("a malformed destination is refused before anything is built")
    void malformedDestinationRefused(String to) {
        assertThrows(Flare4jException.class, () -> UnsignedCall.transfer(to, BigInteger.ONE));
    }

    @Test
    @DisplayName("a negative or null value is refused")
    void badValueRefused() {
        String to = "0x000000000000000000000000000000000000dEaD";
        assertThrows(Flare4jException.class, () -> UnsignedCall.transfer(to, BigInteger.valueOf(-1)));
        assertThrows(Flare4jException.class, () -> UnsignedCall.transfer(to, null));
        assertThrows(Flare4jException.class, () -> new UnsignedCall(to, null, BigInteger.ZERO));
    }

    @Test
    @DisplayName("calldata is copied in BOTH directions")
    void calldataIsCopied() {
        // The first version only checked the inbound copy while its name claimed full immutability.
        // A record hands out the field itself, so the outbound half was missing: an audit layer
        // reading call.data() could have altered what later got signed.
        byte[] data = {1, 2, 3};
        UnsignedCall call = UnsignedCall.of("0x000000000000000000000000000000000000dead", data);

        data[0] = 9;
        assertEquals("0x010203", call.dataHex(), "inbound copy");

        byte[] handedOut = call.data();
        handedOut[0] = 9;
        assertEquals("0x010203", call.dataHex(), "outbound copy");
        assertEquals(1, call.data()[0]);
    }

    @Test
    @DisplayName("two identical calls are equal, so they can be deduplicated")
    void valueEquality() {
        // A record with a byte[] compares it by reference. Dedup is the standard defence against
        // sending the same payment twice, and this is the natural key for it.
        UnsignedCall a = UnsignedCall.of("0x000000000000000000000000000000000000dead", new byte[] {1, 2});
        UnsignedCall b = UnsignedCall.of("0x000000000000000000000000000000000000dead", new byte[] {1, 2});
        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());

        UnsignedCall different = UnsignedCall.of("0x000000000000000000000000000000000000dead", new byte[] {1, 3});
        assertNotEquals(a, different);
    }

    @Test
    @DisplayName("a mixed-case address with a broken EIP-55 checksum is refused")
    void checksumIsVerified() {
        // A transposed digit in a funds destination is silent otherwise. Mixed case carries a
        // checksum precisely so this is catchable.
        String valid = org.web3j.crypto.Keys.toChecksumAddress("0x8fa3c0a4b1e2d7f6905c3b8e1a4d2f6c7b9e0a13");
        assertEquals(valid, UnsignedCall.transfer(valid, BigInteger.ONE).to());

        char[] broken = valid.toCharArray();
        char last = broken[broken.length - 1];
        broken[broken.length - 1] = broken[broken.length - 2];
        broken[broken.length - 2] = last;
        String transposed = new String(broken);
        if (!org.web3j.crypto.Keys.toChecksumAddress(transposed).equals(transposed)) {
            assertThrows(Flare4jException.class, () -> UnsignedCall.transfer(transposed, BigInteger.ONE));
        }

        // All lowercase carries no checksum to verify, so it stays accepted.
        assertEquals(
                valid.toLowerCase(),
                UnsignedCall.transfer(valid.toLowerCase(), BigInteger.ONE).to());
    }

    @Test
    @DisplayName("a gas policy is mandatory and must be positive")
    void gasPolicyValidation() {
        // No default exists on purpose. An absurd gas estimate is the classic way an automated
        // sender empties an account, and a default would be a guess about someone else's risk.
        assertThrows(Flare4jException.class, () -> GasPolicy.of(0, BigInteger.TEN));
        assertThrows(Flare4jException.class, () -> GasPolicy.of(-1, BigInteger.TEN));
        assertThrows(Flare4jException.class, () -> GasPolicy.of(21_000, BigInteger.ZERO));
        assertThrows(Flare4jException.class, () -> GasPolicy.of(21_000, null));
    }

    @Test
    @DisplayName("a gas policy states its own worst case")
    void worstCaseIsComputable() {
        // So a caller can decide whether they are comfortable before they ever send anything.
        GasPolicy policy = GasPolicy.of(500_000, BigInteger.valueOf(2_000_000_000_000L));
        assertEquals(new BigInteger("1000000000000000000"), policy.worstCaseFeeWei());
    }

    @Test
    @DisplayName("a null signer, client or policy is refused")
    void transactorRequiresEverything() {
        assertThrows(Flare4jException.class, () -> FlareTransactor.using(null, null, null));
    }
}
