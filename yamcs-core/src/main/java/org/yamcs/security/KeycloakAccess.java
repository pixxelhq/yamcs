package org.yamcs.security;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * What a verified Keycloak access token says about a user, for one mission's Yamcs deployment.
 * <ul>
 * <li>Roles: the client roles of each roles client, in {@code resource_access.<client>.roles}. Keycloak has
 * already expanded composite roles. Roles of the first roles client keep their name; roles of the others are named
 * {@code <client>/<role>}, so that equal names in different clients stay apart (see {@link #rolePrefix}).
 * <li>Mission grant: group {@code /missions/<mission>} grants the whole mission; groups
 * {@code /missions/<mission>/<node>} grant single nodes.
 * <li>Disciplines: groups {@code /disciplines/<subsystem>}.
 * </ul>
 * Group paths come from the {@code groups} claim, with full paths. Names are compared exactly.
 */
public class KeycloakAccess {

    /** Expands to the patterns of everything the user is granted in the mission. */
    public static final String GRANTED = "{granted}";

    /** Expands to the patterns of the user's disciplines within what they are granted. */
    public static final String DISCIPLINE = "{discipline}";

    private final String mission;
    private final boolean superuser;
    private final Set<String> roles;
    private final boolean wholeMission;
    private final Set<String> nodes;
    private final Set<String> disciplines;

    public KeycloakAccess(String mission, boolean superuser, Set<String> roles, boolean wholeMission,
            Set<String> nodes, Set<String> disciplines) {
        this.mission = mission;
        this.superuser = superuser;
        this.roles = Collections.unmodifiableSet(new TreeSet<>(roles));
        this.wholeMission = wholeMission;
        this.nodes = Collections.unmodifiableSet(new TreeSet<>(nodes));
        this.disciplines = Collections.unmodifiableSet(new TreeSet<>(disciplines));
    }

    /**
     * What the roles of a roles client are named in Yamcs: nothing before the roles of the first roles client,
     * {@code <client>/} before those of the others.
     */
    public static String rolePrefix(List<String> rolesClients, String client) {
        if (rolesClients.get(0).equals(client)) {
            return "";
        }
        return client + "/";
    }

    /**
     * Reads the roles, mission grant and disciplines from the claims of an access token.
     *
     * @param rolesClients
     *            the clients whose roles are Yamcs roles, the first one first. Only a role of the first one makes a
     *            superuser.
     */
    public static KeycloakAccess fromClaims(JsonObject claims, String mission, List<String> rolesClients,
            String superuserRole) {
        var roles = new TreeSet<String>();
        var resourceAccess = claims.get("resource_access");
        if (resourceAccess != null && resourceAccess.isJsonObject()) {
            for (var client : rolesClients) {
                var clientAccess = resourceAccess.getAsJsonObject().get(client);
                if (clientAccess == null || !clientAccess.isJsonObject()) {
                    continue;
                }
                var prefix = rolePrefix(rolesClients, client);
                for (var role : strings(clientAccess.getAsJsonObject().get("roles"))) {
                    roles.add(prefix + role);
                }
            }
        }

        var wholeMission = false;
        var nodes = new TreeSet<String>();
        var disciplines = new TreeSet<String>();
        for (var path : strings(claims.get("groups"))) {
            var parts = groupParts(path);
            if (parts.size() == 2 && parts.get(0).equals("missions") && parts.get(1).equals(mission)) {
                wholeMission = true;
            } else if (parts.size() == 3 && parts.get(0).equals("missions") && parts.get(1).equals(mission)) {
                nodes.add(parts.get(2));
            } else if (parts.size() == 2 && parts.get(0).equals("disciplines")) {
                disciplines.add(parts.get(1));
            }
        }
        if (wholeMission) {
            nodes.clear();
        }

        return new KeycloakAccess(mission, roles.contains(superuserRole), roles, wholeMission, nodes, disciplines);
    }

    private static List<String> strings(JsonElement element) {
        var result = new ArrayList<String>();
        if (element != null && element.isJsonArray()) {
            for (var item : element.getAsJsonArray()) {
                if (item.isJsonPrimitive()) {
                    result.add(item.getAsString());
                }
            }
        }
        return result;
    }

    private static List<String> groupParts(String path) {
        var parts = new ArrayList<String>();
        for (var part : path.split("/")) {
            if (!part.isEmpty()) {
                parts.add(part);
            }
        }
        return parts;
    }

    public String getMission() {
        return mission;
    }

    public boolean isSuperuser() {
        return superuser;
    }

    /**
     * The client roles of the roles clients, composites expanded, named as {@link #rolePrefix} says.
     */
    public Set<String> getRoles() {
        return roles;
    }

    public boolean hasWholeMission() {
        return wholeMission;
    }

    /**
     * The nodes granted one by one. Empty when the whole mission is granted.
     */
    public Set<String> getNodes() {
        return nodes;
    }

    public Set<String> getDisciplines() {
        return disciplines;
    }

    /**
     * Whether the user may sign in to this mission's Yamcs: a superuser, or granted the mission or one of its nodes.
     */
    public boolean mayEnter() {
        return superuser || wholeMission || !nodes.isEmpty();
    }

    /**
     * Expands the placeholders of an object privilege pattern for this user.
     * <ul>
     * <li>{@value #GRANTED}: {@code /<mission>/.*} for the whole mission, {@code /<mission>/<node>/.*} for each
     * granted node.
     * <li>{@value #DISCIPLINE}: {@code /<mission>/[^/]+/<discipline>/.*} for the whole mission,
     * {@code /<mission>/<node>/<discipline>/.*} for each granted node, for each of the user's disciplines.
     * </ul>
     * Names are escaped, so that they match literally. A pattern without placeholders is returned as is. A placeholder
     * with nothing to expand grants nothing: the result is then empty.
     */
    public List<String> expand(String pattern) {
        var expanded = new ArrayList<String>();
        expanded.add(pattern);
        if (pattern.contains(GRANTED)) {
            expanded = replaceEach(expanded, GRANTED, grantedPatterns());
        }
        if (pattern.contains(DISCIPLINE)) {
            expanded = replaceEach(expanded, DISCIPLINE, disciplinePatterns());
        }
        return expanded;
    }

    private static ArrayList<String> replaceEach(List<String> patterns, String placeholder,
            List<String> replacements) {
        var result = new ArrayList<String>();
        for (var pattern : patterns) {
            for (var replacement : replacements) {
                result.add(pattern.replace(placeholder, replacement));
            }
        }
        return result;
    }

    private List<String> grantedPatterns() {
        var patterns = new ArrayList<String>();
        var missionPrefix = "/" + escape(mission) + "/";
        if (wholeMission) {
            patterns.add(missionPrefix + ".*");
        } else {
            for (var node : nodes) {
                patterns.add(missionPrefix + escape(node) + "/.*");
            }
        }
        return patterns;
    }

    private List<String> disciplinePatterns() {
        var patterns = new ArrayList<String>();
        var missionPrefix = "/" + escape(mission) + "/";
        for (var discipline : disciplines) {
            if (wholeMission) {
                patterns.add(missionPrefix + "[^/]+/" + escape(discipline) + "/.*");
            } else {
                for (var node : nodes) {
                    patterns.add(missionPrefix + escape(node) + "/" + escape(discipline) + "/.*");
                }
            }
        }
        return patterns;
    }

    /**
     * Escapes the regular expression metacharacters of a name, so that it matches literally.
     */
    static String escape(String name) {
        var escaped = new StringBuilder(name.length());
        for (var c : name.toCharArray()) {
            if ("\\.[]{}()*+-?^$|".indexOf(c) != -1) {
                escaped.append('\\');
            }
            escaped.append(c);
        }
        return escaped.toString();
    }

    /**
     * Describes what the user is granted, for log messages.
     */
    public String describeGrant() {
        if (superuser) {
            return "superuser";
        } else if (wholeMission) {
            return "mission " + mission;
        } else if (!nodes.isEmpty()) {
            return "nodes " + String.join(", ", nodes) + " of mission " + mission;
        } else {
            return "nothing in mission " + mission;
        }
    }
}
