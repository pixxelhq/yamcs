package org.yamcs.tests;

import java.util.Arrays;

import org.yamcs.Spec;
import org.yamcs.YConfiguration;
import org.yamcs.security.AuthenticationException;
import org.yamcs.security.AuthenticationInfo;
import org.yamcs.security.AuthenticationToken;
import org.yamcs.security.AuthorizationAuthority;
import org.yamcs.security.AuthorizationInfo;
import org.yamcs.security.SystemPrivilege;
import org.yamcs.security.UsernamePasswordToken;

/**
 * An authorization authority for tests: {@code boss} is a superuser, {@code eve} a viewer that may read events. Both
 * sign in with the password {@code secret}.
 */
public class FakeAuthorizationAuthority implements AuthorizationAuthority {

    static final String PASSWORD = "secret";

    @Override
    public Spec getSpec() {
        return new Spec();
    }

    @Override
    public void init(YConfiguration args) {
    }

    @Override
    public AuthenticationInfo getAuthenticationInfo(AuthenticationToken token) throws AuthenticationException {
        if (token instanceof UsernamePasswordToken credentials) {
            var username = credentials.getPrincipal();
            if (!username.equals("boss") && !username.equals("eve")) {
                return null;
            }
            if (!Arrays.equals(PASSWORD.toCharArray(), credentials.getPassword())) {
                throw new AuthenticationException("Password does not match");
            }
            var info = new AuthenticationInfo(this, username);
            info.addExternalIdentity(getClass().getName(), username);
            return info;
        }
        return null;
    }

    @Override
    public AuthorizationInfo getAuthorizationInfo(AuthenticationInfo authenticationInfo) {
        if (authenticationInfo.getAuthenticator() != this) {
            return null;
        }
        var authz = new AuthorizationInfo();
        if (authenticationInfo.getUsername().equals("boss")) {
            authz.addRole("admins");
            authz.grantSuperuser();
        } else {
            authz.addRole("viewers");
            authz.addSystemPrivilege(SystemPrivilege.ReadEvents);
        }
        return authz;
    }

    @Override
    public boolean verifyValidity(AuthenticationInfo authenticationInfo) {
        return true;
    }

    @Override
    public String getAuthorizationSource() {
        return "the test authority";
    }
}
