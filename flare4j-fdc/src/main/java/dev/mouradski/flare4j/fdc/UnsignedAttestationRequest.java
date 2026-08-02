package dev.mouradski.flare4j.fdc;

import java.math.BigInteger;
import java.util.HexFormat;

import dev.mouradski.flare4j.core.Flare4jException;

/**
 * Everything needed to submit an attestation request, assembled but not signed.
 *
 * <p>This is as far as a read-only SDK can honestly go. flare4j resolves the FdcHub address, encodes
 * the call and reads the fee the contract will require — then hands the result over. Signing and
 * broadcasting stay with the caller, who owns the key.
 *
 * <pre>{@code
 * UnsignedAttestationRequest tx = fdc.prepareSubmission(abiEncodedRequest);
 * // sign tx.to() / tx.data() / tx.valueWei() with your own signer, then send it
 * }</pre>
 *
 * <h2>Where the request bytes come from</h2>
 *
 * <p>Not from here. An {@code abiEncodedRequest} embeds a message integrity code computed over the
 * attestation <em>response</em>, which only the verifier service can produce, and that service
 * requires an API key. flare4j takes the bytes you obtained and does the rest.
 *
 * @param to the FdcHub, resolved through the registry
 * @param data calldata for {@code requestAttestation(bytes)}
 * @param valueWei the fee the contract requires; sending less is rejected on chain
 */
public record UnsignedAttestationRequest(String to, byte[] data, BigInteger valueWei) {

    public UnsignedAttestationRequest {
        if (to == null || to.isBlank()) {
            throw new Flare4jException("to must not be blank");
        }
        if (data == null || data.length == 0) {
            throw new Flare4jException("data must not be empty");
        }
        if (valueWei == null || valueWei.signum() < 0) {
            throw new Flare4jException("valueWei must not be null or negative");
        }
        data = data.clone();
    }

    public String dataHex() {
        return "0x" + HexFormat.of().formatHex(data);
    }

    @Override
    public String toString() {
        return "requestAttestation to " + to + " with " + valueWei + " wei, " + data.length + " bytes of calldata";
    }
}
