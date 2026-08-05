package dev.mouradski.flare4j.fdc;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import org.web3j.abi.FunctionEncoder;
import org.web3j.abi.FunctionReturnDecoder;
import org.web3j.abi.TypeReference;
import org.web3j.abi.datatypes.DynamicBytes;
import org.web3j.abi.datatypes.Function;
import org.web3j.abi.datatypes.Type;
import org.web3j.abi.datatypes.generated.Bytes32;
import org.web3j.abi.datatypes.generated.Uint256;
import org.web3j.crypto.Hash;
import org.web3j.protocol.core.DefaultBlockParameterName;
import org.web3j.protocol.core.methods.request.Transaction;
import org.web3j.protocol.core.methods.response.EthCall;
import org.web3j.protocol.exceptions.ClientConnectionException;
import org.web3j.utils.Numeric;

import dev.mouradski.flare4j.core.ContractCallException;
import dev.mouradski.flare4j.core.Flare4jException;
import dev.mouradski.flare4j.core.FlareClient;
import dev.mouradski.flare4j.core.FlareProtocol;
import dev.mouradski.flare4j.core.MerkleVerifier;
import dev.mouradski.flare4j.core.RevertDecoder;
import dev.mouradski.flare4j.core.RoundStatus;
import dev.mouradski.flare4j.core.RpcException;
import dev.mouradski.flare4j.core.UnsignedCall;

/** Reads FDC state over {@code eth_call}, and verifies proofs locally. */
public final class DefaultFdcClient implements FdcClient {

    private final FlareClient client;

    private DefaultFdcClient(FlareClient client) {
        this.client = client;
    }

    public static FdcClient of(FlareClient client) {
        if (client == null) {
            throw new Flare4jException("client must not be null");
        }
        return new DefaultFdcClient(client);
    }

    @Override
    public long currentRound() {
        return client.votingRounds().currentRoundId();
    }

    @Override
    public RoundStatus roundStatus(long votingRound) {
        return client.relay().statusOf(FlareProtocol.FDC, votingRound);
    }

    @Override
    public Optional<byte[]> merkleRoot(long votingRound) {
        return client.relay().merkleRoot(FlareProtocol.FDC, votingRound);
    }

    @Override
    public Optional<BigInteger> requestFee(AttestationType type, SourceId source) {
        // typeAndSourceFees is total: it answers zero rather than reverting, and zero is exactly
        // the contract's own notion of "not supported" — getRequestFee reverts precisely when the
        // fee would be zero. So there is nothing to disambiguate and no revert to catch.
        Function fn = new Function(
                "typeAndSourceFees",
                List.of(new Bytes32(feeKey(type, source))),
                List.of(new TypeReference<Uint256>() {}));

        BigInteger fee = ((Uint256) callFeeConfig(fn).get(0)).getValue();
        return fee.signum() == 0 ? Optional.empty() : Optional.of(fee);
    }

    @Override
    public Optional<BigInteger> requestFee(byte[] abiEncodedRequest) {
        requireRequestBytes(abiEncodedRequest);
        // Only the first 64 bytes decide the fee — verified against the contract with 64, 96 and
        // 224 byte requests, all answering identically. So the whole request is not needed.
        return requestFee(typeOf(abiEncodedRequest), sourceOf(abiEncodedRequest));
    }

    @Override
    public UnsignedCall prepareSubmission(byte[] abiEncodedRequest) {
        requireRequestBytes(abiEncodedRequest);
        BigInteger fee = requestFee(abiEncodedRequest)
                .orElseThrow(() -> new Flare4jException("This attestation type and source pair is not supported on "
                        + client.network() + ", so a request would be rejected. Pair: "
                        + typeOf(abiEncodedRequest) + " / " + sourceOf(abiEncodedRequest)));

        Function fn = new Function("requestAttestation", List.of(new DynamicBytes(abiEncodedRequest)), List.of());
        return new UnsignedCall(
                client.registry().fdcHub(), Numeric.hexStringToByteArray(FunctionEncoder.encode(fn)), fee);
    }

    @Override
    public boolean verify(FdcProof proof) {
        if (proof == null) {
            throw new Flare4jException("proof must not be null");
        }
        // The contract checks the declared type alongside the proof; so does this. Without it, a
        // proof of one attestation type could be presented as another.
        if (proof.declaredType() != proof.type()) {
            return false;
        }
        Optional<byte[]> root = merkleRoot(proof.votingRound());
        if (root.isEmpty()) {
            // Nothing to verify against. Comparing anyway would reduce an empty proof to 0 == 0 and
            // accept everything — which is how the Relay's own verify() can be made to return true
            // for a round that has no root.
            return false;
        }
        return MerkleVerifier.verify(proof.leaf(), proof.merkleProof(), root.get());
    }

    // --- encoding helpers, package-private so tests can pin them --------------------------------

    /** The 64-byte prefix every attestation request starts with: type then source, in that order. */
    static byte[] requestPrefix(AttestationType type, SourceId source) {
        if (type == null || source == null) {
            throw new Flare4jException("type and source must not be null");
        }
        byte[] out = new byte[64];
        System.arraycopy(type.id(), 0, out, 0, 32);
        System.arraycopy(source.id(), 0, out, 32, 32);
        return out;
    }

    /** The key the fee configuration is stored under: keccak of the two words concatenated. */
    static byte[] feeKey(AttestationType type, SourceId source) {
        return Hash.sha3(requestPrefix(type, source));
    }

    static AttestationType typeOf(byte[] request) {
        return AttestationType.byId(Arrays.copyOfRange(request, 0, 32));
    }

    static SourceId sourceOf(byte[] request) {
        byte[] raw = Arrays.copyOfRange(request, 32, 64);
        int end = 32;
        while (end > 0 && raw[end - 1] == 0) {
            end--;
        }
        if (end == 0) {
            throw new Flare4jException("The request declares an empty source id");
        }
        return SourceId.of(new String(raw, 0, end, StandardCharsets.US_ASCII));
    }

    private static void requireRequestBytes(byte[] request) {
        if (request == null || request.length < 64) {
            throw new Flare4jException("An attestation request carries its type and source in the first 64 bytes; got "
                    + (request == null ? "null" : request.length + " bytes"));
        }
    }

    @Override
    public boolean verifyOnChain(FdcProof proof) {
        if (proof == null) {
            throw new Flare4jException("proof must not be null");
        }
        // Resolved every call, never cached: FdcVerification is a proxy behind an upgradeable
        // implementation, and the response struct layouts change with it.
        String to = client.registry().addressOf("FdcVerification");

        EthCall response;
        try {
            response = client.web3j()
                    .ethCall(
                            Transaction.createEthCallTransaction(null, to, ProofCalldata.encode(proof)),
                            DefaultBlockParameterName.LATEST)
                    .send();
        } catch (IOException | ClientConnectionException e) {
            throw new RpcException("FdcVerification." + proof.type() + " failed on " + client.network(), e);
        }

        if (response.hasError()) {
            // A proof that simply does not hold answers false. A revert means the call never got as
            // far as folding it: either this SDK built the calldata wrongly, or the response bytes
            // are not a valid encoding of this type — a truncated dynamic field, or a length that
            // claims more content than is there. Reporting either as "not proved" would hide the
            // real fault behind a plausible answer.
            throw new ContractCallException(
                    "FdcVerification could not decode a " + proof.type() + " proof. A proof that merely fails to "
                            + "verify answers false, so a revert means the bytes never reached the fold: either "
                            + "the calldata was built wrongly, or the response is not a valid encoding of this "
                            + "type. " + response.getError().getMessage(),
                    RevertDecoder.reasonOf(response.getError().getData()).orElse(null));
        }

        String value = response.getValue();
        if (value == null || value.length() != 66) {
            throw new RpcException(
                    "FdcVerification." + proof.type() + " answered with " + value + " rather than a single bool");
        }
        return value.endsWith("1");
    }

    // --- transport ------------------------------------------------------------------------------

    private List<Type> callFeeConfig(Function fn) {
        String to = client.registry().addressOf("FdcRequestFeeConfigurations");
        EthCall response;
        try {
            response = client.web3j()
                    .ethCall(
                            Transaction.createEthCallTransaction(null, to, FunctionEncoder.encode(fn)),
                            DefaultBlockParameterName.LATEST)
                    .send();
        } catch (IOException | ClientConnectionException e) {
            throw new RpcException("FDC call '" + fn.getName() + "' failed on " + client.network(), e);
        }
        if (response.hasError()) {
            throw new ContractCallException(
                    "FDC call '" + fn.getName() + "' was rejected: "
                            + response.getError().getMessage(),
                    RevertDecoder.reasonOf(response.getError().getData()).orElse(null));
        }
        List<Type> out = FunctionReturnDecoder.decode(response.getValue(), fn.getOutputParameters());
        if (out.isEmpty()) {
            throw new RpcException("Could not decode the response of " + fn.getName());
        }
        return out;
    }
}
