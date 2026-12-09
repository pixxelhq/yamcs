package org.yamcs.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

public class KeycloakRoleAttributesTest {

    @Test
    public void rolesAreReadAgainOnlyWhenOlderThanTheMaximumAge() throws IOException {
        var clock = new AtomicLong(0);
        var fetches = new AtomicInteger();
        var roles = new KeycloakRoleAttributes(() -> {
            fetches.incrementAndGet();
            return Map.of("viewer", Map.of());
        }, 60_000, clock::get);

        roles.get();
        clock.set(59_999);
        roles.get();
        assertEquals(1, fetches.get());

        clock.set(60_000);
        roles.get();
        assertEquals(2, fetches.get());
    }

    @Test
    public void aFailedReadIsNotHiddenBehindAnOutdatedCopy() throws IOException {
        var clock = new AtomicLong(0);
        var fail = new boolean[] { false };
        var roles = new KeycloakRoleAttributes(() -> {
            if (fail[0]) {
                throw new IOException("Keycloak is down");
            }
            return Map.of("viewer", Map.of());
        }, 1_000, clock::get);

        roles.get();
        fail[0] = true;
        clock.set(5_000);
        assertThrows(IOException.class, roles::get);
    }
}
