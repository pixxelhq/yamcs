package org.yamcs.security;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import org.yamcs.InitException;
import org.yamcs.Spec;
import org.yamcs.Spec.OptionType;
import org.yamcs.YConfiguration;
import org.yamcs.YamcsServer;
import org.yamcs.logging.Log;
import org.yamcs.security.JwksVerifier.JwtVerificationException;

import com.google.gson.JsonObject;

/**
 * Signs users in through Keycloak (OpenID Connect), and takes their roles and privileges from Keycloak.
 * <p>
 * One Yamcs deployment serves one mission. A user may sign in if they hold the superuser role, or belong to the group
 * {@code /missions/<mission>} or one of its node groups {@code /missions/<mission>/<node>}.
 * <p>
 * Yamcs roles are client roles of the roles clients (default {@code yamcs}), read from the access token with
 * composites expanded. With several roles clients, typically one shared by every mission and one of this mission,
 * roles of the later ones are named {@code <client>/<role>}. Their privileges are role attributes, with the keys of {@code roles.yaml}: {@code System} lists
 * system privileges, every object privilege type ({@code Command}, {@code ReadParameter}, ...) lists object patterns.
 * Object patterns may use the placeholders of {@link KeycloakAccess#expand(String)}. The attributes are read through
 * the Keycloak admin API, as the service account of the Yamcs client.
 * <p>
 * This module is an {@link AuthorizationAuthority}: roles, privileges and the superuser attribute cannot be edited in
 * Yamcs while it is configured. They are evaluated at sign-in.
 */
public class KeycloakAuthModule extends OpenIDAuthModule implements AuthorizationAuthority {

    private static final Log log = new Log(KeycloakAuthModule.class);
    private static final long CLOCK_SKEW = 60; // seconds
    private static final String SYSTEM = "System";

    private String issuer;
    private String clientId;
    private String mission;
    private List<String> rolesClients;
    private String superuserRole;
    private KeycloakRoleAttributes roleAttributes;

    @Override
    public Spec getSpec() {
        var spec = super.getSpec();
        spec.getOption("issuer").withRequired(true);
        // Several applications share one realm, so one Keycloak session covers all of them. Signing out of Yamcs leaves
        // that session alone and only takes Yamcs out of it.
        spec.getOption("endSessionOnLogout").withDefault(false);
        spec.addOption("mission", OptionType.STRING).withRequired(true);
        spec.addOption("rolesClient", OptionType.LIST_OR_ELEMENT).withElementType(OptionType.STRING)
                .withDefault("yamcs");
        spec.addOption("superuserRole", OptionType.STRING).withDefault("superuser");
        spec.addOption("adminUrl", OptionType.STRING);
        spec.addOption("rolesMaxAge", OptionType.INTEGER).withDefault(60);
        return spec;
    }

    @Override
    public void init(YConfiguration args) throws InitException {
        super.init(args);
        issuer = args.getString("issuer");
        clientId = args.getString("clientId");
        mission = args.getString("mission");
        rolesClients = List.copyOf(args.<String> getList("rolesClient"));
        if (rolesClients.isEmpty()) {
            throw new InitException("The option rolesClient needs at least one client");
        }
        if (Set.copyOf(rolesClients).size() != rolesClients.size()) {
            throw new InitException("The option rolesClient names a client twice: " + rolesClients);
        }
        superuserRole = args.getString("superuserRole");

        var realmUrl = stripTrailingSlash(issuer);
        var tokenUrl = args.getString("tokenEndpoint", realmUrl + "/protocol/openid-connect/token");
        var adminUrl = args.containsKey("adminUrl")
                ? stripTrailingSlash(args.getString("adminUrl"))
                : adminUrlOf(issuer);
        var rolesMaxAge = args.getInt("rolesMaxAge") * 1000L;

        var adminClient = new KeycloakAdminClient(tokenUrl, adminUrl, clientId, args.getString("clientSecret"),
                rolesClients, args.getBoolean("verifyTls"), System::currentTimeMillis);
        roleAttributes = new KeycloakRoleAttributes(adminClient, rolesMaxAge, System::currentTimeMillis);
        log.info("Roles and privileges of mission {} come from Keycloak clients {}", mission, rolesClients);
    }

    /**
     * The admin API of the realm of an issuer: {@code <base>/realms/<realm>} becomes
     * {@code <base>/admin/realms/<realm>}.
     */
    static String adminUrlOf(String issuer) throws InitException {
        var realmUrl = stripTrailingSlash(issuer);
        var idx = realmUrl.lastIndexOf("/realms/");
        if (idx == -1) {
            throw new InitException("Cannot derive the Keycloak admin API from issuer '" + issuer
                    + "'. Set the option adminUrl.");
        }
        return realmUrl.substring(0, idx) + "/admin" + realmUrl.substring(idx);
    }

    private static String stripTrailingSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    @Override
    protected OpenIDAuthenticationInfo createAuthenticationInfo(String redirectUri, String idToken,
            String accessToken, String refreshToken, String username, JsonObject idTokenClaims)
            throws AuthenticationException {
        var verifier = getJwksVerifier();
        if (verifier == null) {
            throw new AuthenticationException("The signing keys of Keycloak are not known yet");
        }

        JsonObject claims;
        try {
            claims = verifier.verify(accessToken);
            var subject = idTokenClaims.get("sub").getAsString();
            validateAccessTokenClaims(claims, issuer, clientId, subject, System.currentTimeMillis() / 1000);
        } catch (JwtVerificationException e) {
            throw new AuthenticationException("Invalid access token: " + e.getMessage());
        }

        var access = KeycloakAccess.fromClaims(claims, mission, rolesClients, superuserRole);
        if (!access.mayEnter()) {
            log.info("Refusing sign-in of {}: not granted mission {} or any of its nodes", username, mission);
            throw new AuthenticationException("You have no access to mission " + mission);
        }
        log.debug("{} signs in with roles {} and access to {}", username, access.getRoles(), access.describeGrant());

        return new KeycloakAuthenticationInfo(this, redirectUri, idToken, accessToken, refreshToken, username,
                idTokenClaims, access);
    }

    /**
     * Validates the claims of an access token that Keycloak issued to this client, together with an ID Token for the
     * same user.
     *
     * @param now
     *            current time, in seconds since epoch
     */
    static void validateAccessTokenClaims(JsonObject claims, String issuer, String clientId, String subject,
            long now) throws JwtVerificationException {
        if (!issuer.equals(stringOrNull(claims, "iss"))) {
            throw new JwtVerificationException("Unexpected iss: " + stringOrNull(claims, "iss"));
        }
        if (!clientId.equals(stringOrNull(claims, "azp"))) {
            throw new JwtVerificationException("Token was not issued to this client");
        }
        if (!subject.equals(stringOrNull(claims, "sub"))) {
            throw new JwtVerificationException("Access token and ID Token are about different users");
        }
        var typ = stringOrNull(claims, "typ");
        if (typ != null && !typ.equals("Bearer")) {
            throw new JwtVerificationException("Not an access token: " + typ);
        }
        var exp = claims.get("exp");
        if (exp == null || !exp.isJsonPrimitive() || !exp.getAsJsonPrimitive().isNumber()) {
            throw new JwtVerificationException("Missing exp");
        }
        if (now > exp.getAsLong() + CLOCK_SKEW) {
            throw new JwtVerificationException("Token expired");
        }
    }

    private static String stringOrNull(JsonObject claims, String key) {
        var element = claims.get(key);
        return (element != null && element.isJsonPrimitive()) ? element.getAsString() : null;
    }

    @Override
    public AuthorizationInfo getAuthorizationInfo(AuthenticationInfo authenticationInfo)
            throws AuthorizationException {
        if (!(authenticationInfo instanceof KeycloakAuthenticationInfo info) || info.getAuthenticator() != this) {
            return null;
        }

        var access = info.getAccess();
        if (access.isSuperuser()) {
            return authorize(access, Map.of(), Set.of(), Set.of());
        }

        Map<String, Map<String, List<String>>> attributes;
        try {
            attributes = roleAttributes.get();
        } catch (IOException e) {
            throw new AuthorizationException("Could not read the Yamcs roles from Keycloak: " + e.getMessage(), e);
        }
        var securityStore = YamcsServer.getServer().getSecurityStore();
        return authorize(access, attributes, securityStore.getObjectPrivilegeTypes(),
                securityStore.getSystemPrivileges());
    }

    /**
     * Grants what the user's roles say: the superuser attribute, the role names, and the privileges in the attributes
     * of each role, with placeholders expanded.
     *
     * @param roleAttributes
     *            the attributes of each role of the roles client, by role name
     * @param objectPrivilegeTypes
     *            the object privilege types Yamcs knows. Other attribute keys grant nothing.
     * @param systemPrivileges
     *            the system privileges Yamcs knows. Others are granted, with a warning.
     */
    static AuthorizationInfo authorize(KeycloakAccess access, Map<String, Map<String, List<String>>> roleAttributes,
            Set<ObjectPrivilegeType> objectPrivilegeTypes, Set<SystemPrivilege> systemPrivileges) {
        var authz = new AuthorizationInfo();
        for (var role : access.getRoles()) {
            authz.addRole(role);
        }
        if (access.isSuperuser()) {
            authz.grantSuperuser();
            return authz;
        }

        for (var role : access.getRoles()) {
            var attributes = roleAttributes.get(role);
            if (attributes == null) {
                log.warn("Role '{}' is in the access token, but Keycloak did not list it", role);
                continue;
            }
            for (var entry : attributes.entrySet()) {
                var key = entry.getKey();
                if (key.equals(SYSTEM)) {
                    for (var name : entry.getValue()) {
                        var privilege = new SystemPrivilege(name);
                        if (!systemPrivileges.contains(privilege)) {
                            log.warn("Role '{}' grants system privilege '{}', which Yamcs does not know", role, name);
                        }
                        authz.addSystemPrivilege(privilege);
                    }
                    continue;
                }

                var type = new ObjectPrivilegeType(key);
                if (!objectPrivilegeTypes.contains(type)) {
                    log.warn("Role '{}' has attribute '{}', which is not a privilege type; it grants nothing",
                            role, key);
                    continue;
                }
                for (var pattern : entry.getValue()) {
                    for (var object : access.expand(pattern)) {
                        if (isValidPattern(object)) {
                            authz.addObjectPrivilege(new ObjectPrivilege(type, object));
                        } else {
                            log.warn("Role '{}' has an invalid {} pattern '{}'; it grants nothing",
                                    role, key, pattern);
                        }
                    }
                }
            }
        }
        return authz;
    }

    private static boolean isValidPattern(String pattern) {
        try {
            Pattern.compile(pattern);
            return true;
        } catch (PatternSyntaxException e) {
            return false;
        }
    }

    @Override
    public String getAuthorizationSource() {
        return "Keycloak (roles of clients " + String.join(", ", rolesClients) + ")";
    }

    public String getMission() {
        return mission;
    }
}
