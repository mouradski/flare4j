package dev.mouradski.flare4j.core;

import java.io.IOException;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import org.web3j.abi.FunctionEncoder;
import org.web3j.abi.FunctionReturnDecoder;
import org.web3j.abi.TypeReference;
import org.web3j.abi.datatypes.Address;
import org.web3j.abi.datatypes.DynamicArray;
import org.web3j.abi.datatypes.Function;
import org.web3j.abi.datatypes.Type;
import org.web3j.abi.datatypes.Utf8String;
import org.web3j.abi.datatypes.generated.Uint256;
import org.web3j.abi.datatypes.generated.Uint8;
import org.web3j.protocol.core.DefaultBlockParameterName;
import org.web3j.protocol.core.methods.request.Transaction;
import org.web3j.protocol.core.methods.response.EthCall;
import org.web3j.protocol.exceptions.ClientConnectionException;

/** Reads WNat over {@code eth_call}. Resolves the contract through the registry, never hardcoded. */
public final class DefaultWNatClient implements WNatClient {

    private static final Pattern ADDRESS = Pattern.compile("0x[0-9a-fA-F]{40}");

    private final FlareClient client;

    private DefaultWNatClient(FlareClient client) {
        this.client = client;
    }

    public static WNatClient of(FlareClient client) {
        if (client == null) {
            throw new Flare4jException("client must not be null");
        }
        return new DefaultWNatClient(client);
    }

    @Override
    public String name() {
        return ((Utf8String) callOne(new Function("name", List.of(), List.of(new TypeReference<Utf8String>() {}))))
                .getValue();
    }

    @Override
    public String symbol() {
        return ((Utf8String) callOne(new Function("symbol", List.of(), List.of(new TypeReference<Utf8String>() {}))))
                .getValue();
    }

    @Override
    public int decimals() {
        return ((Uint8) callOne(new Function("decimals", List.of(), List.of(new TypeReference<Uint8>() {}))))
                .getValue()
                .intValueExact();
    }

    @Override
    public BigInteger totalSupply() {
        return uint("totalSupply");
    }

    @Override
    public BigInteger balanceOf(String address) {
        return uintOfAddress("balanceOf", address);
    }

    @Override
    public BigInteger votePowerOf(String address) {
        return uintOfAddress("votePowerOf", address);
    }

    @Override
    public BigInteger undelegatedVotePowerOf(String address) {
        return uintOfAddress("undelegatedVotePowerOf", address);
    }

    @Override
    public BigInteger totalVotePower() {
        return uint("totalVotePower");
    }

    @Override
    public BigInteger votePowerFromTo(String from, String to) {
        Function fn = new Function(
                "votePowerFromTo",
                List.of(new Address(requireAddress(from, "from")), new Address(requireAddress(to, "to"))),
                List.of(new TypeReference<Uint256>() {}));
        return ((Uint256) callOne(fn)).getValue();
    }

    @Override
    public DelegationInfo delegatesOf(String address) {
        Function fn = delegatesOfFunction(address);
        String data = rawCall(fn);
        return decodeDelegations(data);
    }

    private static Function delegatesOfFunction(String address) {
        return new Function(
                "delegatesOf",
                List.of(new Address(requireAddress(address, "address"))),
                List.of(
                        new TypeReference<DynamicArray<Address>>() {},
                        new TypeReference<DynamicArray<Uint256>>() {},
                        new TypeReference<Uint256>() {},
                        new TypeReference<Uint256>() {}));
    }

    /**
     * Decodes the four-part answer of {@code delegatesOf}.
     *
     * <p>Package-private so the populated case can be tested on a synthetic payload: no account on
     * the testnet was found delegating, and the public RPC caps {@code eth_getLogs} at 30 blocks,
     * which makes hunting for one impractical.
     *
     * <p>Note the layout: the two counts sit as static words in the head, ahead of the array data,
     * even though two dynamic arrays are declared before them.
     */
    static DelegationInfo decodeDelegations(String returnData) {
        Function fn = delegatesOfFunction("0x0000000000000000000000000000000000000000");
        List<Type> out = FunctionReturnDecoder.decode(returnData, fn.getOutputParameters());
        if (out.size() != 4) {
            throw new RpcException("Expected four values from delegatesOf, decoded " + out.size());
        }

        @SuppressWarnings("unchecked")
        List<Address> delegates = ((DynamicArray<Address>) out.get(0)).getValue();
        @SuppressWarnings("unchecked")
        List<Uint256> bips = ((DynamicArray<Uint256>) out.get(1)).getValue();
        BigInteger count = ((Uint256) out.get(2)).getValue();
        DelegationMode mode = DelegationMode.fromValue(((Uint256) out.get(3)).getValue());

        if (delegates.size() != bips.size()) {
            throw new RpcException(
                    "delegatesOf returned " + delegates.size() + " delegates but " + bips.size() + " shares");
        }
        if (count.intValueExact() != delegates.size()) {
            // The contract reports the count separately from the array length; a mismatch means we
            // decoded something other than what was sent.
            throw new RpcException(
                    "delegatesOf reported a count of " + count + " but returned " + delegates.size() + " delegates");
        }

        List<Delegation> result = new ArrayList<>(delegates.size());
        for (int i = 0; i < delegates.size(); i++) {
            result.add(new Delegation(delegates.get(i).getValue(), bips.get(i).getValue()));
        }
        return new DelegationInfo(mode, result);
    }

    // --- helpers -------------------------------------------------------------------------------

    private BigInteger uint(String method) {
        return ((Uint256) callOne(new Function(method, List.of(), List.of(new TypeReference<Uint256>() {}))))
                .getValue();
    }

    private BigInteger uintOfAddress(String method, String address) {
        Function fn = new Function(
                method,
                List.of(new Address(requireAddress(address, "address"))),
                List.of(new TypeReference<Uint256>() {}));
        return ((Uint256) callOne(fn)).getValue();
    }

    private static String requireAddress(String address, String label) {
        if (address == null || !ADDRESS.matcher(address).matches()) {
            throw new Flare4jException(label + " must be a 20-byte hex address, got: " + address);
        }
        return address;
    }

    private Type callOne(Function fn) {
        List<Type> out = FunctionReturnDecoder.decode(rawCall(fn), fn.getOutputParameters());
        if (out.isEmpty()) {
            throw new RpcException("Could not decode the response of WNat." + fn.getName());
        }
        return out.get(0);
    }

    private String rawCall(Function fn) {
        String to = client.registry().wNat();
        EthCall response;
        try {
            response = client.web3j()
                    .ethCall(
                            Transaction.createEthCallTransaction(null, to, FunctionEncoder.encode(fn)),
                            DefaultBlockParameterName.LATEST)
                    .send();
        } catch (IOException | ClientConnectionException e) {
            throw new RpcException("WNat call '" + fn.getName() + "' failed on " + client.network(), e);
        }

        if (response.hasError()) {
            throw new ContractCallException(
                    "WNat call '" + fn.getName() + "' was rejected: "
                            + response.getError().getMessage(),
                    RevertDecoder.reasonOf(response.getError().getData()).orElse(null));
        }
        String value = response.getValue();
        if (value == null || value.equals("0x")) {
            throw new RpcException("WNat call '" + fn.getName() + "' returned no data");
        }
        return value;
    }
}
