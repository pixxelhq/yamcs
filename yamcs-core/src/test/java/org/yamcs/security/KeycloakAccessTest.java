package org.yamcs.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

public class KeycloakAccessTest {

    private static final List<String> YAMCS = List.of("yamcs");

    private static JsonObject claims(List<String> roles, String... groups) {
        var claims = new JsonObject();
        var roleArray = new JsonArray();
        roles.forEach(roleArray::add);
        var clientAccess = new JsonObject();
        clientAccess.add("roles", roleArray);
        var resourceAccess = new JsonObject();
        resourceAccess.add("yamcs", clientAccess);
        claims.add("resource_access", resourceAccess);

        var groupArray = new JsonArray();
        for (var group : groups) {
            groupArray.add(group);
        }
        claims.add("groups", groupArray);
        return claims;
    }

    private static KeycloakAccess access(List<String> roles, String... groups) {
        return KeycloakAccess.fromClaims(claims(roles, groups), "X", YAMCS, "superuser");
    }

    @Test
    public void readsRolesOfTheRolesClientOnly() {
        var claims = claims(List.of("viewer", "commander"), "/missions/X");
        var otherClient = new JsonObject();
        var otherRoles = new JsonArray();
        otherRoles.add("superuser");
        otherClient.add("roles", otherRoles);
        claims.getAsJsonObject("resource_access").add("hermes-api", otherClient);

        var access = KeycloakAccess.fromClaims(claims, "X", YAMCS, "superuser");
        assertEquals(Set.of("viewer", "commander"), access.getRoles());
        assertFalse(access.isSuperuser());
    }

    @Test
    public void rolesOfLaterRolesClientsAreNamedAfterTheirClient() {
        var claims = claims(List.of("viewer", "superuser"), "/missions/X");
        var missionClient = new JsonObject();
        var missionRoles = new JsonArray();
        missionRoles.add("viewer");
        missionRoles.add("fire-operator");
        missionRoles.add("superuser");
        missionClient.add("roles", missionRoles);
        claims.getAsJsonObject("resource_access").add("yamcs-x", missionClient);

        var access = KeycloakAccess.fromClaims(claims, "X", List.of("yamcs", "yamcs-x"), "superuser");
        assertEquals(Set.of("viewer", "superuser", "yamcs-x/viewer", "yamcs-x/fire-operator", "yamcs-x/superuser"),
                access.getRoles());
        assertTrue(access.isSuperuser());
    }

    @Test
    public void onlyTheFirstRolesClientMakesASuperuser() {
        var claims = claims(List.of("viewer"), "/missions/X");
        var missionClient = new JsonObject();
        var missionRoles = new JsonArray();
        missionRoles.add("superuser");
        missionClient.add("roles", missionRoles);
        claims.getAsJsonObject("resource_access").add("yamcs-x", missionClient);

        var access = KeycloakAccess.fromClaims(claims, "X", List.of("yamcs", "yamcs-x"), "superuser");
        assertFalse(access.isSuperuser());
    }

    @Test
    public void aRolesClientMissingFromTheTokenGrantsNothing() {
        var access = KeycloakAccess.fromClaims(claims(List.of("viewer"), "/missions/X"), "X",
                List.of("yamcs", "yamcs-x"), "superuser");
        assertEquals(Set.of("viewer"), access.getRoles());
    }

    @Test
    public void theSuperuserRoleMakesASuperuserWithoutAMissionGrant() {
        var access = access(List.of("superuser"));
        assertTrue(access.isSuperuser());
        assertTrue(access.mayEnter());
    }

    @Test
    public void aMissionGroupGrantsTheWholeMission() {
        var access = access(List.of("viewer"), "/missions/X", "/missions/X/OBC");
        assertTrue(access.hasWholeMission());
        assertEquals(Set.of(), access.getNodes(), "a whole-mission grant covers every node");
        assertTrue(access.mayEnter());
    }

    @Test
    public void nodeGroupsGrantSingleNodes() {
        var access = access(List.of("viewer"), "/missions/X/OBC", "/missions/X/PAYLOAD");
        assertFalse(access.hasWholeMission());
        assertEquals(Set.of("OBC", "PAYLOAD"), access.getNodes());
        assertTrue(access.mayEnter());
    }

    @Test
    public void groupsOfOtherMissionsGrantNothingHere() {
        var access = access(List.of("commander"), "/missions/Y", "/missions/Y/OBC", "/missions", "/disciplines");
        assertFalse(access.mayEnter());
        assertEquals(List.of(), access.expand(KeycloakAccess.GRANTED));
    }

    @Test
    public void disciplinesComeFromDisciplineGroups() {
        var access = access(List.of(), "/missions/X", "/disciplines/AOCS", "/disciplines/COM", "/yamcs/viewers");
        assertEquals(Set.of("AOCS", "COM"), access.getDisciplines());
    }

    @Test
    public void grantedExpandsToTheMissionOrEachNode() {
        assertEquals(List.of("/X/.*"), access(List.of(), "/missions/X").expand("{granted}"));
        assertEquals(List.of("/X/OBC/.*", "/X/PAYLOAD/.*"),
                access(List.of(), "/missions/X/PAYLOAD", "/missions/X/OBC").expand("{granted}"));
    }

    @Test
    public void disciplineExpandsWithinWhatIsGranted() {
        var wholeMission = access(List.of(), "/missions/X", "/disciplines/AOCS", "/disciplines/COM");
        assertEquals(List.of("/X/[^/]+/AOCS/.*", "/X/[^/]+/COM/.*"), wholeMission.expand("{discipline}"));

        var oneNode = access(List.of(), "/missions/X/OBC", "/disciplines/COM");
        assertEquals(List.of("/X/OBC/COM/.*"), oneNode.expand("{discipline}"));
    }

    @Test
    public void expandedPatternsMatchOnlyTheirSubtree() {
        var access = access(List.of(), "/missions/X/OBC", "/disciplines/COM");
        var pattern = access.expand("{discipline}").get(0);
        assertTrue("/X/OBC/COM/TX_ON".matches(pattern));
        assertFalse("/X/OBC/AOCS/SET_MODE".matches(pattern));
        assertFalse("/X/PAYLOAD/COM/TX_ON".matches(pattern));
        assertFalse("/Y/OBC/COM/TX_ON".matches(pattern));
    }

    @Test
    public void aPlaceholderWithNothingToExpandGrantsNothing() {
        var noDisciplines = access(List.of(), "/missions/X");
        assertEquals(List.of(), noDisciplines.expand("{discipline}"));
    }

    @Test
    public void patternsWithoutPlaceholdersAreKept() {
        var access = access(List.of(), "/missions/X");
        assertEquals(List.of("/X/OBC/.*/Temp.*"), access.expand("/X/OBC/.*/Temp.*"));
    }

    @Test
    public void namesAreMatchedLiterally() {
        var access = KeycloakAccess.fromClaims(claims(List.of(), "/missions/M.1", "/disciplines/A+B"), "M.1", YAMCS,
                "superuser");
        var pattern = access.expand("{discipline}").get(0);
        assertTrue("/M.1/OBC/A+B/CMD".matches(pattern));
        assertFalse("/MX1/OBC/A+B/CMD".matches(pattern));
        assertFalse("/M.1/OBC/AAB/CMD".matches(pattern));
    }

    @Test
    public void missingClaimsGrantNothing() {
        var access = KeycloakAccess.fromClaims(new JsonObject(), "X", YAMCS, "superuser");
        assertEquals(Set.of(), access.getRoles());
        assertFalse(access.mayEnter());
    }
}
