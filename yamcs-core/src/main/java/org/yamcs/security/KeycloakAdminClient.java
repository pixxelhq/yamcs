package org.yamcs.security;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.security.KeyManagementException;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

import javax.net.ssl.HttpsURLConnection;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

/**
 * Reads the roles of the roles clients, with their attributes, through the Keycloak admin API. Roles are named as
 * {@link KeycloakAccess#rolePrefix} says, the same as in {@link KeycloakAccess#getRoles()}.
 * <p>
 * Signs in with the client credentials grant, as the service account of the Yamcs client. That service account needs
 * the {@code realm-management} role {@code view-clients}, and the client needs the {@code kc-admin-api} client scope:
 * Keycloak only accepts admin API tokens whose audience is the admin API.
 */
public class KeycloakAdminClient implements KeycloakRoleAttributes.Fetcher {

    private static final int HTTP_TIMEOUT = 10_000;
    private static final int PAGE_SIZE = 100;
    // Request a new service account token this long before the current one expires
    private static final long TOKEN_MARGIN = 30_000;

    private final String tokenUrl;
    private final String adminUrl;
    private final String clientId;
    private final String clientSecret;
    private final List<String> rolesClients;
    private final boolean verifyTls;
    private final LongSupplier clock;

    private String accessToken;
    private long accessTokenExpiresAt;
    // Internal ids of the roles clients, by client id
    private final Map<String, String> clientUuids = new HashMap<>();

    /**
     * @param tokenUrl
     *            the token endpoint of the realm
     * @param adminUrl
     *            the admin API of the realm, for example {@code https://keycloak.example.com/admin/realms/myrealm}
     */
    public KeycloakAdminClient(String tokenUrl, String adminUrl, String clientId, String clientSecret,
            List<String> rolesClients, boolean verifyTls, LongSupplier clock) {
        this.tokenUrl = tokenUrl;
        this.adminUrl = adminUrl;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.rolesClients = List.copyOf(rolesClients);
        this.verifyTls = verifyTls;
        this.clock = clock;
    }

    @Override
    public synchronized Map<String, Map<String, List<String>>> fetch() throws IOException {
        var token = serviceAccountToken();
        var roles = new LinkedHashMap<String, Map<String, List<String>>>();
        for (var client : rolesClients) {
            fetchRoles(token, client, roles);
        }
        return roles;
    }

    private void fetchRoles(String token, String client, Map<String, Map<String, List<String>>> roles)
            throws IOException {
        var uuid = clientUuids.get(client);
        if (uuid == null) {
            uuid = findClientUuid(token, client);
            clientUuids.put(client, uuid);
        }

        var prefix = KeycloakAccess.rolePrefix(rolesClients, client);
        var first = 0;
        while (true) {
            var url = adminUrl + "/clients/" + uuid + "/roles?briefRepresentation=false"
                    + "&first=" + first + "&max=" + PAGE_SIZE;
            JsonArray page;
            try {
                page = getJsonArray(url, token, "list the roles of client '" + client + "'");
            } catch (IOException e) {
                clientUuids.remove(client); // The client may have been recreated
                throw e;
            }
            readRoles(page, prefix, roles);
            if (page.size() < PAGE_SIZE) {
                return;
            }
            first += PAGE_SIZE;
        }
    }

    /**
     * Reads role representations of the admin API: names, with a prefix before each, and attributes. Attribute values
     * are lists of strings.
     */
    static void readRoles(JsonArray representations, String prefix, Map<String, Map<String, List<String>>> roles) {
        for (var element : representations) {
            if (!element.isJsonObject()) {
                continue;
            }
            var representation = element.getAsJsonObject();
            var name = representation.get("name");
            if (name == null || !name.isJsonPrimitive()) {
                continue;
            }

            var attributes = new LinkedHashMap<String, List<String>>();
            var attributesElement = representation.get("attributes");
            if (attributesElement != null && attributesElement.isJsonObject()) {
                for (var entry : attributesElement.getAsJsonObject().entrySet()) {
                    attributes.put(entry.getKey(), strings(entry.getValue()));
                }
            }
            roles.put(prefix + name.getAsString(), attributes);
        }
    }

    private static List<String> strings(JsonElement element) {
        var values = new ArrayList<String>();
        if (element.isJsonArray()) {
            for (var item : element.getAsJsonArray()) {
                if (item.isJsonPrimitive()) {
                    values.add(item.getAsString());
                }
            }
        } else if (element.isJsonPrimitive()) {
            values.add(element.getAsString());
        }
        return values;
    }

    private String findClientUuid(String token, String rolesClient) throws IOException {
        var url = adminUrl + "/clients?clientId=" + URLEncoder.encode(rolesClient, UTF_8);
        var clients = getJsonArray(url, token, "find client '" + rolesClient + "'");
        for (var element : clients) {
            if (element.isJsonObject()) {
                var client = element.getAsJsonObject();
                var foundClientId = client.get("clientId");
                var id = client.get("id");
                if (foundClientId != null && rolesClient.equals(foundClientId.getAsString()) && id != null) {
                    return id.getAsString();
                }
            }
        }
        throw new IOException("Keycloak has no client '" + rolesClient + "', which should hold the Yamcs roles");
    }

    private String serviceAccountToken() throws IOException {
        var now = clock.getAsLong();
        if (accessToken != null && now < accessTokenExpiresAt - TOKEN_MARGIN) {
            return accessToken;
        }

        HttpURLConnection conn = null;
        try {
            conn = openConnection(tokenUrl);
            conn.setRequestMethod("POST");
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            conn.setRequestProperty("Authorization",
                    OpenIDAuthModule.generateAuthorizationHeader(clientId, clientSecret));
            conn.setDoOutput(true);
            conn.getOutputStream().write("grant_type=client_credentials".getBytes(UTF_8));

            var statusCode = conn.getResponseCode();
            if (statusCode != 200) {
                throw new IOException("Keycloak refused to sign in the service account of client '" + clientId
                        + "' (" + readErrorBody(conn) + "). Enable service accounts for that client.");
            }
            var response = readJson(conn.getInputStream());
            if (!response.isJsonObject() || !response.getAsJsonObject().has("access_token")) {
                throw new IOException("Keycloak sent no access token for the service account of client '"
                        + clientId + "'");
            }
            var body = response.getAsJsonObject();
            accessToken = body.get("access_token").getAsString();
            var expiresIn = body.has("expires_in") ? body.get("expires_in").getAsLong() : 60;
            accessTokenExpiresAt = now + expiresIn * 1000L;
            return accessToken;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private JsonArray getJsonArray(String url, String token, String purpose) throws IOException {
        HttpURLConnection conn = null;
        try {
            conn = openConnection(url);
            conn.setRequestProperty("Authorization", "Bearer " + token);
            conn.setRequestProperty("Accept", "application/json");

            var statusCode = conn.getResponseCode();
            if (statusCode == 401 || statusCode == 403) {
                // A token that expired early, or a service account without the needed role
                accessToken = null;
                throw new IOException("Keycloak did not allow the service account of client '" + clientId
                        + "' to " + purpose + " (" + readErrorBody(conn) + "). It needs the realm-management role"
                        + " view-clients, and the client the kc-admin-api client scope.");
            } else if (statusCode != 200) {
                throw new IOException("Could not " + purpose + " in Keycloak (" + readErrorBody(conn) + ")");
            }
            var response = readJson(conn.getInputStream());
            if (!response.isJsonArray()) {
                throw new IOException("Could not " + purpose + " in Keycloak: unexpected response from " + url);
            }
            return response.getAsJsonArray();
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private HttpURLConnection openConnection(String url) throws IOException {
        var conn = (HttpURLConnection) URI.create(url).toURL().openConnection();
        conn.setConnectTimeout(HTTP_TIMEOUT);
        conn.setReadTimeout(HTTP_TIMEOUT);
        if (!verifyTls && (conn instanceof HttpsURLConnection httpsConn)) {
            try {
                HttpsUrlConnectionUtils.makeInsecure(httpsConn);
            } catch (NoSuchAlgorithmException | KeyManagementException e) {
                throw new IOException("Failed to configure HTTPS connection", e);
            }
        }
        return conn;
    }

    private static JsonElement readJson(InputStream stream) throws IOException {
        try (var in = new InputStreamReader(stream, UTF_8)) {
            return JsonParser.parseReader(in);
        } catch (JsonParseException e) {
            throw new IOException("Keycloak sent invalid JSON", e);
        }
    }

    private static String readErrorBody(HttpURLConnection conn) throws IOException {
        var stream = conn.getErrorStream();
        if (stream == null) {
            return "HTTP " + conn.getResponseCode();
        }
        try (stream) {
            return "HTTP " + conn.getResponseCode() + ": " + new String(stream.readAllBytes(), UTF_8);
        }
    }
}
