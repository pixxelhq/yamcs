package org.yamcs.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.yamcs.InitException;
import org.yamcs.security.JwksVerifier.JwtVerificationException;

import com.google.gson.JsonObject;

public class KeycloakAuthModuleTest {

    private static final String ISSUER = "https://keycloak.example.com/realms/myrealm";
    private static final long NOW = 1_800_000_000L;

    private static final Set<ObjectPrivilegeType> OBJECT_TYPES = Set.of(ObjectPrivilegeType.Command,
            ObjectPrivilegeType.ReadParameter, ObjectPrivilegeType.ReadPacket);
    private static final Set<SystemPrivilege> SYSTEM_PRIVILEGES = Set.of(SystemPrivilege.GetMissionDatabase,
            SystemPrivilege.ReadEvents, SystemPrivilege.ControlCommandQueue);

    private static final Map<String, Map<String, List<String>>> ROLES = Map.of(
            "viewer", Map.of(
                    "System", List.of("GetMissionDatabase", "ReadEvents"),
                    "ReadParameter", List.of("{granted}")),
            "subsystem-commander", Map.of(
                    "Command", List.of("{discipline}")),
            "commander", Map.of(
                    "System", List.of("ControlCommandQueue"),
                    "Command", List.of("{granted}")));

    private static KeycloakAccess access(boolean superuser, Set<String> roles, boolean wholeMission, Set<String> nodes,
            Set<String> disciplines) {
        return new KeycloakAccess("X", superuser, roles, wholeMission, nodes, disciplines);
    }

    private static Set<String> objects(AuthorizationInfo authz, ObjectPrivilegeType type) {
        var objects = new HashSet<String>();
        for (var privilege : authz.getObjectPrivileges()) {
            if (privilege.getType().equals(type)) {
                objects.add(privilege.getObject());
            }
        }
        return objects;
    }

    @Test
    public void rolesGrantTheirAttributesWithPlaceholdersExpanded() {
        var aocs = access(false, Set.of("viewer", "subsystem-commander"), true, Set.of(), Set.of("AOCS"));
        var authz = KeycloakAuthModule.authorize(aocs, ROLES, OBJECT_TYPES, SYSTEM_PRIVILEGES);

        assertFalse(authz.isSuperuser());
        assertEquals(Set.of("viewer", "subsystem-commander"), authz.getRoles());
        assertEquals(Set.of(SystemPrivilege.GetMissionDatabase, SystemPrivilege.ReadEvents),
                authz.getSystemPrivileges());
        assertEquals(Set.of("/X/.*"), objects(authz, ObjectPrivilegeType.ReadParameter));
        assertEquals(Set.of("/X/[^/]+/AOCS/.*"), objects(authz, ObjectPrivilegeType.Command));
    }

    @Test
    public void aNodeGrantLimitsEveryPlaceholderToThatNode() {
        var comOnObc = access(false, Set.of("viewer", "subsystem-commander"), false, Set.of("OBC"), Set.of("COM"));
        var authz = KeycloakAuthModule.authorize(comOnObc, ROLES, OBJECT_TYPES, SYSTEM_PRIVILEGES);

        assertEquals(Set.of("/X/OBC/.*"), objects(authz, ObjectPrivilegeType.ReadParameter));
        assertEquals(Set.of("/X/OBC/COM/.*"), objects(authz, ObjectPrivilegeType.Command));
    }

    @Test
    public void aRoleOfAMissionClientAddsToTheSharedRoles() {
        var roles = new HashMap<>(ROLES);
        roles.put("yamcs-x/viewer", Map.of("ReadPacket", List.of("/X/PAYLOAD/HK")));
        roles.put("yamcs-x/fire-operator", Map.of("Command", List.of("/X/PAYLOAD/FIRE")));
        var operator = access(false, Set.of("viewer", "yamcs-x/viewer", "yamcs-x/fire-operator"), false,
                Set.of("OBC"), Set.of());
        var authz = KeycloakAuthModule.authorize(operator, roles, OBJECT_TYPES, SYSTEM_PRIVILEGES);

        assertEquals(Set.of("/X/OBC/.*"), objects(authz, ObjectPrivilegeType.ReadParameter),
                "the shared viewer keeps its own attributes beside the mission's viewer");
        assertEquals(Set.of("/X/PAYLOAD/HK"), objects(authz, ObjectPrivilegeType.ReadPacket));
        assertEquals(Set.of("/X/PAYLOAD/FIRE"), objects(authz, ObjectPrivilegeType.Command));
    }

    @Test
    public void aSuperuserNeedsNoRoleAttributes() {
        var root = access(true, Set.of("superuser"), false, Set.of(), Set.of());
        var authz = KeycloakAuthModule.authorize(root, Map.of(), Set.of(), Set.of());
        assertTrue(authz.isSuperuser());
        assertEquals(Set.of("superuser"), authz.getRoles());
    }

    @Test
    public void unknownRolesAndAttributesGrantNothing() {
        var roles = Map.of(
                "odd", Map.of(
                        "Comand", List.of("/X/.*"),
                        "ReadPacket", List.of("/X/(unclosed")));
        var someone = access(false, Set.of("odd", "deleted-role"), true, Set.of(), Set.of());
        var authz = KeycloakAuthModule.authorize(someone, roles, OBJECT_TYPES, SYSTEM_PRIVILEGES);

        assertEquals(Set.of(), authz.getObjectPrivileges(), "a misspelt type or an invalid pattern grants nothing");
        assertEquals(Set.of(), authz.getSystemPrivileges());
        assertEquals(Set.of("odd", "deleted-role"), authz.getRoles());
    }

    @Test
    public void systemPrivilegesYamcsDoesNotKnowAreStillGranted() {
        var roles = Map.of("plugin-role", Map.of("System", List.of("ControlPluginThing")));
        var someone = access(false, Set.of("plugin-role"), true, Set.of(), Set.of());
        var authz = KeycloakAuthModule.authorize(someone, roles, OBJECT_TYPES, SYSTEM_PRIVILEGES);
        assertEquals(Set.of(new SystemPrivilege("ControlPluginThing")), authz.getSystemPrivileges());
    }

    @Test
    public void theAdminApiIsDerivedFromTheIssuer() throws InitException {
        assertEquals("https://keycloak.example.com/admin/realms/myrealm", KeycloakAuthModule.adminUrlOf(ISSUER));
        assertEquals("http://localhost:8080/kc/admin/realms/myrealm",
                KeycloakAuthModule.adminUrlOf("http://localhost:8080/kc/realms/myrealm/"));
        assertThrows(InitException.class, () -> KeycloakAuthModule.adminUrlOf("https://idp.example.com/oauth2"));
    }

    private static JsonObject accessTokenClaims() {
        var claims = new JsonObject();
        claims.addProperty("iss", ISSUER);
        claims.addProperty("azp", "yamcs-x");
        claims.addProperty("sub", "user-1");
        claims.addProperty("typ", "Bearer");
        claims.addProperty("exp", NOW + 300);
        return claims;
    }

    @Test
    public void anAccessTokenForThisClientAndUserIsAccepted() throws JwtVerificationException {
        KeycloakAuthModule.validateAccessTokenClaims(accessTokenClaims(), ISSUER, "yamcs-x", "user-1", NOW);
    }

    @Test
    public void anAccessTokenIsRefusedWhenAnythingDoesNotMatch() {
        var otherIssuer = accessTokenClaims();
        otherIssuer.addProperty("iss", "https://keycloak.example.com/realms/other");
        var otherClient = accessTokenClaims();
        otherClient.addProperty("azp", "hermes-web");
        var otherUser = accessTokenClaims();
        otherUser.addProperty("sub", "user-2");
        var refreshToken = accessTokenClaims();
        refreshToken.addProperty("typ", "Refresh");
        var expired = accessTokenClaims();
        expired.addProperty("exp", NOW - 3600);
        var noExpiry = accessTokenClaims();
        noExpiry.remove("exp");

        for (var claims : List.of(otherIssuer, otherClient, otherUser, refreshToken, expired, noExpiry)) {
            assertThrows(JwtVerificationException.class,
                    () -> KeycloakAuthModule.validateAccessTokenClaims(claims, ISSUER, "yamcs-x", "user-1", NOW),
                    claims.toString());
        }
    }
}
