package org.yamcs.security;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonArray;
import com.google.gson.JsonParser;

public class KeycloakAdminClientTest {

    @Test
    public void roleRepresentationsOfTheAdminApiAreRead() {
        var page = (JsonArray) JsonParser.parseString("""
                [
                  {"id": "1", "name": "viewer", "composite": false, "clientRole": true,
                   "attributes": {"System": ["ReadEvents", "GetMissionDatabase"], "ReadParameter": ["{granted}"]}},
                  {"id": "2", "name": "superuser", "composite": false, "clientRole": true, "attributes": {}},
                  {"id": "3", "name": "no-attributes"},
                  {"id": "4"}
                ]
                """);
        var roles = new LinkedHashMap<String, Map<String, List<String>>>();
        KeycloakAdminClient.readRoles(page, "", roles);

        assertEquals(List.of("viewer", "superuser", "no-attributes"), List.copyOf(roles.keySet()));
        assertEquals(List.of("ReadEvents", "GetMissionDatabase"), roles.get("viewer").get("System"));
        assertEquals(List.of("{granted}"), roles.get("viewer").get("ReadParameter"));
        assertEquals(Map.of(), roles.get("no-attributes"));
    }

    @Test
    public void rolesOfALaterRolesClientGetItsPrefix() {
        var page = (JsonArray) JsonParser.parseString("""
                [{"name": "fire-operator", "attributes": {"Command": ["/X/PAYLOAD/FIRE"]}}]
                """);
        var roles = new LinkedHashMap<String, Map<String, List<String>>>();
        roles.put("viewer", Map.of());
        KeycloakAdminClient.readRoles(page, KeycloakAccess.rolePrefix(List.of("yamcs", "yamcs-x"), "yamcs-x"), roles);

        assertEquals(List.of("viewer", "yamcs-x/fire-operator"), List.copyOf(roles.keySet()));
        assertEquals(List.of("/X/PAYLOAD/FIRE"), roles.get("yamcs-x/fire-operator").get("Command"));
    }
}
