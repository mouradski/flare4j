package dev.mouradski.flare4j.core;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.web3j.abi.FunctionEncoder;
import org.web3j.abi.FunctionReturnDecoder;
import org.web3j.abi.TypeReference;
import org.web3j.abi.datatypes.Address;
import org.web3j.abi.datatypes.DynamicArray;
import org.web3j.abi.datatypes.Function;
import org.web3j.abi.datatypes.Type;
import org.web3j.abi.datatypes.Utf8String;
import org.web3j.protocol.core.DefaultBlockParameterName;
import org.web3j.protocol.core.methods.request.Transaction;
import org.web3j.protocol.core.methods.response.EthCall;
import org.web3j.protocol.exceptions.ClientConnectionException;

/**
 * Resolves Flare contract addresses by name, at runtime.
 *
 * <p>The registry address below is the <strong>only</strong> address flare4j is allowed to hardcode.
 * It is identical on all four networks — not merely the address, but the deployed runtime bytecode,
 * byte for byte. Everything else is looked up through it, because Flare re-points names across
 * protocol upgrades.
 *
 * <pre>{@code
 * String ftso = flare.registry().addressOf("FtsoV2");
 * }</pre>
 *
 * <h2>Two things that will bite you</h2>
 *
 * <p><b>Lookups are exactly case-sensitive and are not trimmed.</b> {@code "ftsoV2"},
 * {@code "FTSOv2"} and {@code "FtsoV2 "} all resolve to the zero address rather than failing.
 * {@link #addressOf(String)} converts that into {@link ContractNotRegisteredException}.
 *
 * <p><b>The registry degrades per element, FtsoV2 does not.</b> A batch lookup here returns the
 * zero address for the entries it cannot resolve and real addresses for the rest. FtsoV2's batch
 * price read has the opposite behaviour and reverts the whole call. Do not generalise one to the
 * other.
 *
 * <h2>Caching</h2>
 *
 * <p>Entries are cached <em>by name</em> with a configurable TTL, never persisted across restarts,
 * and never deduplicated by address. Deduplicating would be wrong: several names deliberately point
 * at the same contract ({@code FlareSystemsManager} and {@code ProtocolsV2},
 * {@code RewardManager} and {@code RewardsV2}, {@code Relay} and {@code RandomNumberV2}) because
 * they are versioned interface views of it, and collapsing them loses the name to ABI mapping.
 *
 * <p>How often Flare re-points a name is not documented, so the TTL is a configurable guess rather
 * than a value derived from the protocol.
 */
public final class ContractRegistry {

    /** The FlareContractRegistry, identical on Flare, Songbird, Coston2 and Coston. */
    public static final String ADDRESS = "0xaD67FE66660Fb8dFE9d6b1b4240d8650e30F6019";

    /** Default lifetime of a cached name to address mapping. */
    public static final Duration DEFAULT_CACHE_TTL = Duration.ofHours(1);

    private static final String ZERO_ADDRESS = "0x0000000000000000000000000000000000000000";

    private final FlareClient client;
    private final Duration cacheTtl;
    private final Map<String, CacheEntry> cache = new ConcurrentHashMap<>();

    ContractRegistry(FlareClient client, Duration cacheTtl) {
        this.client = client;
        this.cacheTtl = cacheTtl;
    }

    /**
     * Resolves one contract name.
     *
     * @param name the exact registered name, e.g. {@code "FtsoV2"} — case-sensitive
     * @throws ContractNotRegisteredException if the name resolves to the zero address
     */
    public String addressOf(String name) {
        if (name == null || name.isEmpty()) {
            throw new Flare4jException("contract name must not be empty");
        }

        CacheEntry cached = cache.get(name);
        if (cached != null && cached.isFresh()) {
            return cached.address;
        }

        Function fn = new Function(
                "getContractAddressByName", List.of(new Utf8String(name)), List.of(new TypeReference<Address>() {}));

        List<Type> decoded = call(fn);
        String address = ((Address) decoded.get(0)).getValue();
        requireRegistered(name, address);

        cache.put(name, new CacheEntry(address, Instant.now().plus(cacheTtl)));
        return address;
    }

    /**
     * Resolves several names in one call.
     *
     * <p>Unresolvable entries raise {@link ContractNotRegisteredException} just as
     * {@link #addressOf(String)} does — the underlying call degrades silently per element, and
     * letting a zero address through would only defer the failure.
     */
    public Map<String, String> addressesOf(List<String> names) {
        if (names == null || names.isEmpty()) {
            return Map.of();
        }

        Function fn = new Function(
                "getContractAddressesByName",
                List.of(new DynamicArray<>(
                        Utf8String.class, names.stream().map(Utf8String::new).toList())),
                List.of(new TypeReference<DynamicArray<Address>>() {}));

        List<Type> decoded = call(fn);
        @SuppressWarnings("unchecked")
        List<Address> addresses = ((DynamicArray<Address>) decoded.get(0)).getValue();

        if (addresses.size() != names.size()) {
            throw new RpcException(
                    "Registry returned " + addresses.size() + " addresses for " + names.size() + " names");
        }

        Map<String, String> result = new LinkedHashMap<>();
        Instant expiry = Instant.now().plus(cacheTtl);
        for (int i = 0; i < names.size(); i++) {
            String name = names.get(i);
            String address = addresses.get(i).getValue();
            requireRegistered(name, address);
            cache.put(name, new CacheEntry(address, expiry));
            result.put(name, address);
        }
        return result;
    }

    /**
     * The whole catalogue, as registered on the connected network.
     *
     * <p>Never cache a copy of this in code: the catalogue differs per network — 69 entries on
     * Coston2 against 67 on Flare at the time of writing — and grows across upgrades.
     *
     * @return name to address, in the order the registry returned them
     */
    public Map<String, String> allContracts() {
        Function fn = new Function(
                "getAllContracts",
                List.of(),
                List.of(
                        new TypeReference<DynamicArray<Utf8String>>() {},
                        new TypeReference<DynamicArray<Address>>() {}));

        List<Type> decoded = call(fn);
        @SuppressWarnings("unchecked")
        List<Utf8String> names = ((DynamicArray<Utf8String>) decoded.get(0)).getValue();
        @SuppressWarnings("unchecked")
        List<Address> addresses = ((DynamicArray<Address>) decoded.get(1)).getValue();

        if (names.size() != addresses.size()) {
            throw new RpcException(
                    "Registry returned " + names.size() + " names but " + addresses.size() + " addresses");
        }

        Map<String, String> result = new LinkedHashMap<>();
        for (int i = 0; i < names.size(); i++) {
            result.put(names.get(i).getValue(), addresses.get(i).getValue());
        }
        return Collections.unmodifiableMap(result);
    }

    /** Drops every cached mapping. Call this after a known protocol upgrade. */
    public void clearCache() {
        cache.clear();
    }

    // --- typed shortcuts for the names flare4j itself needs -------------------------------------

    public String ftsoV2() {
        return addressOf("FtsoV2");
    }

    public String wNat() {
        return addressOf("WNat");
    }

    public String fdcHub() {
        return addressOf("FdcHub");
    }

    public String fdcVerification() {
        return addressOf("FdcVerification");
    }

    public String relay() {
        return addressOf("Relay");
    }

    public String ftsoFeedIdConverter() {
        return addressOf("FtsoFeedIdConverter");
    }

    public String fastUpdatesConfiguration() {
        return addressOf("FastUpdatesConfiguration");
    }

    // --- internals -----------------------------------------------------------------------------

    private void requireRegistered(String name, String address) {
        if (address == null || isZero(address)) {
            throw new ContractNotRegisteredException(name, client.network());
        }
    }

    private static boolean isZero(String address) {
        return ZERO_ADDRESS.equalsIgnoreCase(address);
    }

    private List<Type> call(Function fn) {
        String data = FunctionEncoder.encode(fn);
        EthCall response;
        try {
            response = client.web3j()
                    .ethCall(
                            Transaction.createEthCallTransaction(null, ADDRESS, data), DefaultBlockParameterName.LATEST)
                    .send();
        } catch (IOException | ClientConnectionException e) {
            throw new RpcException("Registry call '" + fn.getName() + "' failed on " + client.network(), e);
        }

        if (response.hasError()) {
            throw new RpcException("Registry call '" + fn.getName() + "' rejected by the node: "
                    + response.getError().getMessage());
        }

        String value = response.getValue();
        if (value == null || value.equals("0x")) {
            throw new RpcException("Registry call '" + fn.getName() + "' returned no data. " + "Check that " + ADDRESS
                    + " holds code on " + client.network() + ".");
        }

        List<Type> decoded = new ArrayList<>(FunctionReturnDecoder.decode(value, fn.getOutputParameters()));
        if (decoded.isEmpty()) {
            throw new RpcException("Could not decode the response of '" + fn.getName() + "'");
        }
        return decoded;
    }

    private record CacheEntry(String address, Instant expiresAt) {
        boolean isFresh() {
            return Instant.now().isBefore(expiresAt);
        }
    }
}
