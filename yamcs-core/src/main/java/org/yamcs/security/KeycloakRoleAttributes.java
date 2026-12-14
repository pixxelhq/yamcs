package org.yamcs.security;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * The attributes of each role of the roles client, read from Keycloak and kept for a while.
 * <p>
 * Read again when older than the maximum age. If that fails, the error is passed on: privileges are not granted from
 * an outdated copy.
 */
public class KeycloakRoleAttributes {

    /**
     * Reads the roles of the roles client, by name, with their attributes.
     */
    public interface Fetcher {
        Map<String, Map<String, List<String>>> fetch() throws IOException;
    }

    private final Fetcher fetcher;
    private final long maxAgeMillis;
    private final LongSupplier clock;

    private Map<String, Map<String, List<String>>> roles;
    private long fetchedAt;

    public KeycloakRoleAttributes(Fetcher fetcher, long maxAgeMillis, LongSupplier clock) {
        this.fetcher = fetcher;
        this.maxAgeMillis = maxAgeMillis;
        this.clock = clock;
    }

    /**
     * The attributes of each role, by role name.
     */
    public synchronized Map<String, Map<String, List<String>>> get() throws IOException {
        var now = clock.getAsLong();
        if (roles == null || now - fetchedAt >= maxAgeMillis) {
            roles = Collections.unmodifiableMap(fetcher.fetch());
            fetchedAt = now;
        }
        return roles;
    }
}
