package org.yamcs.security;

/**
 * An {@link AuthModule} that is the only source of the roles, privileges and superuser attribute of the users it
 * authenticates.
 * <p>
 * At every login of such a user, {@link SecurityStore} drops the roles and superuser attribute stored in the
 * {@link Directory}, and asks no other AuthModule for authorization. While an authority is configured, roles,
 * privileges and the superuser attribute cannot be edited in Yamcs: not through the HTTP API, the web interface, or
 * {@code yamcsadmin}. The file {@code roles.yaml} must then not define roles.
 */
public interface AuthorizationAuthority extends AuthModule {

    /**
     * Where roles and privileges are managed instead, for messages to users. For example
     * {@code "Keycloak (client yamcs)"}.
     */
    String getAuthorizationSource();
}
