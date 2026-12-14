package org.yamcs.security;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URL;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.yamcs.Spec;

import com.sun.net.httpserver.HttpServer;

/**
 * Signing out of Yamcs can leave the OpenID server session alone and only revoke Yamcs's own refresh token
 * (RFC 7009), so that other applications signed in through the same session stay signed in.
 */
public class OpenIDRevocationTest {

    private HttpServer server;
    private final AtomicReference<String> method = new AtomicReference<>();
    private final AtomicReference<String> contentType = new AtomicReference<>();
    private final AtomicReference<String> authorization = new AtomicReference<>();
    private final AtomicReference<String> body = new AtomicReference<>();
    private volatile int status = 200;

    @BeforeEach
    public void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/revoke", exchange -> {
            method.set(exchange.getRequestMethod());
            contentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            body.set(new String(exchange.getRequestBody().readAllBytes(), UTF_8));
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    public void stopServer() {
        server.stop(0);
    }

    private HttpURLConnection connect() throws IOException {
        var url = new URL("http://127.0.0.1:" + server.getAddress().getPort() + "/revoke");
        return (HttpURLConnection) url.openConnection();
    }

    @Test
    public void theRefreshTokenIsRevokedAsTheClient() throws IOException {
        var header = OpenIDAuthModule.generateAuthorizationHeader("yamcs-x", "secret");
        var conn = connect();
        try {
            assertTrue(OpenIDAuthModule.postRevocation(conn, header, "refresh/token+1", "refresh_token"));
        } finally {
            conn.disconnect();
        }
        // RFC 7009, section 2.1: a form-encoded POST with the token and its type hint, authenticated as the client
        assertEquals("POST", method.get());
        assertEquals("application/x-www-form-urlencoded", contentType.get());
        assertEquals(header, authorization.get());
        assertEquals("token=refresh%2Ftoken%2B1&token_type_hint=refresh_token", body.get());
    }

    @Test
    public void aRefusedRevocationIsReported() throws IOException {
        status = 400;
        var conn = connect();
        try {
            assertFalse(OpenIDAuthModule.postRevocation(conn, "Basic x", "t", "refresh_token"));
        } finally {
            conn.disconnect();
        }
    }

    @Test
    public void theKeycloakModuleLeavesTheSharedSessionAloneByDefault() {
        Spec openid = new OpenIDAuthModule().getSpec();
        assertEquals(true, openid.getOption("endSessionOnLogout").getDefaultValue());

        Spec keycloak = new KeycloakAuthModule().getSpec();
        assertEquals(false, keycloak.getOption("endSessionOnLogout").getDefaultValue());
    }
}
