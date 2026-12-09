package org.yamcs.security;

import com.google.gson.JsonObject;

/**
 * A sign-in through {@link KeycloakAuthModule}: the OpenID Connect tokens, and what the access token says about the
 * user's roles, mission grant and disciplines at the time of sign-in.
 */
public class KeycloakAuthenticationInfo extends OpenIDAuthenticationInfo {

    private final KeycloakAccess access;

    public KeycloakAuthenticationInfo(KeycloakAuthModule authenticator, String redirectUri, String idToken,
            String accessToken, String refreshToken, String username, JsonObject idTokenClaims,
            KeycloakAccess access) {
        super(authenticator, redirectUri, idToken, accessToken, refreshToken, username, idTokenClaims);
        this.access = access;
    }

    public KeycloakAccess getAccess() {
        return access;
    }
}
