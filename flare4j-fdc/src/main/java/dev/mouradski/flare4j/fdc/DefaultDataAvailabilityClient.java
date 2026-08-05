package dev.mouradski.flare4j.fdc;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

import dev.mouradski.flare4j.core.Flare4jException;
import dev.mouradski.flare4j.core.Network;
import dev.mouradski.flare4j.core.RpcException;

/**
 * Talks to the Data Availability Layer over plain HTTP.
 *
 * <p>Built on the JDK's own HTTP client, and the answer — three hex fields — is read without a JSON
 * library. That is a deliberate choice, not laziness: a library others embed should not force a
 * Jackson version on them, and the classpath here already carries three incompatible ones. The
 * reader below accepts exactly the shape this endpoint returns and raises on anything else, so a
 * changed response is a loud failure rather than a silently empty proof.
 */
public final class DefaultDataAvailabilityClient implements DataAvailabilityClient {

    private static final String PROOF_PATH = "/api/v1/fdc/proof-by-request-round-raw";
    private static final String ROUND_PATH = "/api/v1/fdc/raw?voting_round_id=";
    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    private final String baseUrl;
    private final String apiKey;
    private final HttpClient http;

    private DefaultDataAvailabilityClient(String baseUrl, String apiKey, HttpClient http) {
        this.baseUrl = baseUrl;
        this.apiKey = apiKey;
        this.http = http;
    }

    /** The public DA Layer for a network. No credentials: the service does not ask for any. */
    public static DataAvailabilityClient of(Network network) {
        if (network == null) {
            throw new Flare4jException("network must not be null");
        }
        return of(network.dataAvailabilityUrl(), null);
    }

    /**
     * A DA Layer at a chosen address, optionally behind a key.
     *
     * <p>The public endpoints need no key. This exists for a self-hosted or gated deployment; pass
     * {@code null} for the ordinary case. The key travels in the {@code X-API-KEY} header and is
     * never placed in the URL, where it would end up in access logs.
     */
    public static DataAvailabilityClient of(String baseUrl, String apiKey) {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new Flare4jException("baseUrl must not be blank");
        }
        if (apiKey != null && apiKey.isBlank()) {
            throw new Flare4jException("apiKey must be null or a real key, not blank");
        }
        return new DefaultDataAvailabilityClient(
                baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl,
                apiKey,
                HttpClient.newBuilder().connectTimeout(TIMEOUT).build());
    }

    @Override
    public Optional<FdcProof> proofFor(long votingRoundId, byte[] requestBytes) {
        if (votingRoundId < 0) {
            throw new Flare4jException("votingRoundId must not be negative");
        }
        if (requestBytes == null || requestBytes.length == 0) {
            throw new Flare4jException("requestBytes must not be empty");
        }

        String body = "{\"votingRoundId\":" + votingRoundId + ",\"requestBytes\":\"0x"
                + HexFormat.of().formatHex(requestBytes) + "\"}";

        HttpRequest.Builder request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + PROOF_PATH))
                .timeout(TIMEOUT)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));

        HttpResponse<String> response = send(request);

        int status = response.statusCode();
        if (status == 200) {
            return Optional.of(parse(response.body()));
        }
        if (status == 400 || status == 404) {
            // The service looked and found nothing. Not knowing yet is the normal state of a round
            // that has not finalised, so this is an answer rather than a failure.
            return Optional.empty();
        }
        throw failureFor(status, response.body());
    }

    private HttpResponse<String> send(HttpRequest.Builder request) {
        if (apiKey != null) {
            request.header("X-API-KEY", apiKey);
        }
        try {
            return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new RpcException("The Data Availability Layer at " + baseUrl + " could not be reached", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Flare4jException("Interrupted while talking to the Data Availability Layer", e);
        }
    }

    private Flare4jException failureFor(int status, String body) {
        if (status == 401 || status == 403) {
            return new Flare4jException("The Data Availability Layer at " + baseUrl + " refused the request ("
                    + status + "). The public endpoints need no key, so this is either a gated deployment or a "
                    + "wrong key. Note the attestation verifiers are a different service and do require one.");
        }
        return new RpcException("The Data Availability Layer answered " + status + ": " + excerpt(body));
    }

    @Override
    public List<FdcProof> proofsInRound(long votingRoundId) {
        if (votingRoundId < 0) {
            throw new Flare4jException("votingRoundId must not be negative");
        }
        HttpResponse<String> response = send(HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + ROUND_PATH + votingRoundId))
                .timeout(TIMEOUT)
                .GET());

        int status = response.statusCode();
        if (status == 400 || status == 404) {
            return List.of();
        }
        if (status != 200) {
            throw failureFor(status, response.body());
        }

        List<FdcProof> proofs = new ArrayList<>();
        for (String object : splitObjects(response.body())) {
            proofs.add(parse(object));
        }
        return List.copyOf(proofs);
    }

    /**
     * Splits a flat JSON array of objects into its elements.
     *
     * <p>Depth counting on braces alone is enough because these objects have no nested ones — the
     * only structure inside is the proof array, which uses brackets.
     */
    private static List<String> splitObjects(String json) {
        List<String> objects = new ArrayList<>();
        int depth = 0;
        int start = -1;
        boolean inString = false;
        for (int i = 0; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '"') {
                inString = !inString;
            } else if (!inString && c == '{') {
                if (depth++ == 0) {
                    start = i;
                }
            } else if (!inString && c == '}' && --depth == 0) {
                objects.add(json.substring(start, i + 1));
            }
        }
        return objects;
    }

    // --- reading the answer ---------------------------------------------------------------------

    private static FdcProof parse(String json) {
        String responseHex = requireStringField(json, "response_hex");
        String typeHex = requireStringField(json, "attestation_type");
        List<byte[]> proof = readHexArray(json, "proof");

        AttestationType type = AttestationType.byId(hex(typeHex, "attestation_type"));
        return new FdcProof(type, hex(responseHex, "response_hex"), proof);
    }

    /**
     * Pulls one {@code "name": "value"} string out of a flat JSON object.
     *
     * <p>Values here are hex literals, which contain no escapes, no braces and no quotes, so the
     * span between the quotes is the value. That is only true for this endpoint's shape, which is
     * why {@link #hex} then insists the result really is hex.
     */
    private static String requireStringField(String json, String name) {
        String marker = "\"" + name + "\"";
        int at = json.indexOf(marker);
        if (at < 0) {
            throw new Flare4jException(
                    "The Data Availability Layer answered without a '" + name + "' field: " + excerpt(json));
        }
        int colon = json.indexOf(':', at + marker.length());
        int open = colon < 0 ? -1 : json.indexOf('"', colon);
        int close = open < 0 ? -1 : json.indexOf('"', open + 1);
        if (close < 0) {
            throw new Flare4jException("The '" + name + "' field is not a string: " + excerpt(json));
        }
        return json.substring(open + 1, close);
    }

    private static List<byte[]> readHexArray(String json, String name) {
        String marker = "\"" + name + "\"";
        int at = json.indexOf(marker);
        if (at < 0) {
            throw new Flare4jException(
                    "The Data Availability Layer answered without a '" + name + "' field: " + excerpt(json));
        }
        int open = json.indexOf('[', at + marker.length());
        int close = open < 0 ? -1 : json.indexOf(']', open);
        if (open < 0 || close < 0) {
            throw new Flare4jException("The '" + name + "' field is not an array: " + excerpt(json));
        }

        List<byte[]> siblings = new ArrayList<>();
        String inner = json.substring(open + 1, close);
        int cursor = 0;
        while (true) {
            int quote = inner.indexOf('"', cursor);
            if (quote < 0) {
                break;
            }
            int end = inner.indexOf('"', quote + 1);
            if (end < 0) {
                throw new Flare4jException("The '" + name + "' array is malformed: " + excerpt(json));
            }
            siblings.add(hex(inner.substring(quote + 1, end), name + " element"));
            cursor = end + 1;
        }
        return siblings;
    }

    private static byte[] hex(String value, String what) {
        String body = value.startsWith("0x") || value.startsWith("0X") ? value.substring(2) : value;
        if (body.isEmpty() || body.length() % 2 != 0 || !body.matches("[0-9a-fA-F]+")) {
            throw new Flare4jException("The Data Availability Layer returned a " + what + " that is not hex: " + value);
        }
        return HexFormat.of().parseHex(body);
    }

    private static String excerpt(String body) {
        if (body == null) {
            return "<empty>";
        }
        return body.length() <= 300 ? body : body.substring(0, 300) + "…";
    }
}
