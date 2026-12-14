package org.yamcs.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.yamcs.YConfiguration;
import org.yamcs.YamcsServer;
import org.yamcs.client.ClientException;
import org.yamcs.client.YamcsClient;
import org.yamcs.client.base.ResponseObserver;
import org.yamcs.http.auth.AuthHandler;
import org.yamcs.protobuf.DeleteRoleAssignmentRequest;
import org.yamcs.protobuf.IamApiClient;
import org.yamcs.protobuf.RoleAssignment;
import org.yamcs.protobuf.RoleInfo;
import org.yamcs.protobuf.UpdateUserRequest;
import org.yamcs.protobuf.UserInfo;
import org.yamcs.security.SecurityStore;
import org.yamcs.security.User;
import org.yamcs.utils.FileUtils;

import com.google.protobuf.Empty;

/**
 * With an authorization authority configured, the roles, privileges and superuser attribute of its users come from it
 * alone, and cannot be edited in Yamcs.
 */
public class AuthorizationAuthorityIntegrationTest {

    private static final int PORT = 9192;

    private YamcsClient client;

    @BeforeAll
    public static void startYamcs() throws Exception {
        var dataDir = Path.of(System.getProperty("java.io.tmpdir"), "yamcs-AuthorizationAuthorityTest-data");
        FileUtils.deleteRecursivelyIfExists(dataDir);
        YConfiguration.setupTest("AuthorizationAuthorityTest");
        YamcsServer.getServer().prepareStart();
        YamcsServer.getServer().start();
    }

    @AfterAll
    public static void stopYamcs() throws Exception {
        YamcsServer.getServer().shutDown();
    }

    @BeforeEach
    public void connect() {
        client = YamcsClient.newBuilder("localhost", PORT).withUserAgent("it-junit").build();
    }

    @AfterEach
    public void disconnect() {
        client.close();
    }

    private static SecurityStore securityStore() {
        return YamcsServer.getServer().getSecurityStore();
    }

    /**
     * Gives a user, in the directory, what a local edit would have given: superuser and a role.
     */
    private static void grantLocally(String username) throws Exception {
        var directory = securityStore().getDirectory();
        var user = directory.getUser(username);
        if (user == null) {
            user = new User(username, securityStore().getSystemUser());
            user.confirm();
            user.setSuperuser(true);
            user.addRole("local-role", false);
            directory.addUser(user);
        } else {
            user.setSuperuser(true);
            user.addRole("local-role", false);
            directory.updateUserProperties(user);
        }
    }

    private static List<String> roleNames(UserInfo user) {
        var names = new ArrayList<String>();
        for (RoleInfo role : user.getRolesList()) {
            names.add(role.getName());
        }
        return names;
    }

    private IamApiClient iam() {
        return new IamApiClient(client.getMethodHandler());
    }

    private UserInfo updateUser(UpdateUserRequest request) throws Exception {
        var f = new CompletableFuture<UserInfo>();
        iam().updateUser(null, request, new ResponseObserver<>(f));
        return f.get();
    }

    private static void assertRefused(ExecutionException e) {
        var cause = assertInstanceOf(ClientException.class, e.getCause());
        assertTrue(cause.getMessage().contains("managed in the test authority"), cause.getMessage());
    }

    @Test
    public void theAuthorityReplacesWhatTheDirectoryGrants() throws Exception {
        grantLocally("eve");

        client.login("eve", FakeAuthorizationAuthority.PASSWORD.toCharArray());
        var eve = client.getOwnUserInfo().get();

        assertFalse(eve.getSuperuser(), "the directory's superuser attribute is dropped");
        assertEquals(List.of("viewers"), roleNames(eve), "the directory's roles are dropped");
        assertEquals(List.of("ReadEvents"), eve.getSystemPrivilegesList());
        assertFalse(securityStore().getDirectory().getUser("eve").isSuperuser());
    }

    @Test
    public void theAuthorityGrantsSuperuser() throws Exception {
        client.login("boss", FakeAuthorizationAuthority.PASSWORD.toCharArray());
        var boss = client.getOwnUserInfo().get();
        assertTrue(boss.getSuperuser());
        assertEquals(List.of("admins"), roleNames(boss));
    }

    @Test
    public void rolesAndSuperuserCannotBeEditedLocally() throws Exception {
        client.login("eve", FakeAuthorizationAuthority.PASSWORD.toCharArray());
        client.login("boss", FakeAuthorizationAuthority.PASSWORD.toCharArray());

        var superuser = UpdateUserRequest.newBuilder().setName("eve").setSuperuser(true).build();
        assertRefused(assertThrows(ExecutionException.class, () -> updateUser(superuser)));

        var roles = UpdateUserRequest.newBuilder().setName("eve")
                .setRoleAssignment(RoleAssignment.newBuilder().addRoles("admins")).build();
        assertRefused(assertThrows(ExecutionException.class, () -> updateUser(roles)));

        var deleteRole = DeleteRoleAssignmentRequest.newBuilder().setName("eve").setRole("viewers").build();
        assertRefused(assertThrows(ExecutionException.class, () -> {
            var f = new CompletableFuture<Empty>();
            iam().deleteRoleAssignment(null, deleteRole, new ResponseObserver<>(f));
            f.get();
        }));

        var before = securityStore().getDirectory().getUser("eve").getDisplayName();
        var mixed = UpdateUserRequest.newBuilder().setName("eve").setDisplayName("Mallory").setSuperuser(true)
                .build();
        assertRefused(assertThrows(ExecutionException.class, () -> updateUser(mixed)));
        assertEquals(before, securityStore().getDirectory().getUser("eve").getDisplayName(),
                "a refused request changes nothing");

        var displayName = UpdateUserRequest.newBuilder().setName("eve").setDisplayName("Eve").build();
        assertEquals("Eve", updateUser(displayName).getDisplayName(), "other attributes can still be edited");
    }

    @Test
    public void clientsAreToldWhereRolesAreManaged() {
        var authInfo = AuthHandler.createAuthInfo();
        assertTrue(authInfo.hasExternalAuthorization());
        assertEquals("the test authority", authInfo.getExternalAuthorization().getSource());
    }

    @Test
    public void toolsWithoutASecurityStoreFindTheAuthority() {
        assertEquals(FakeAuthorizationAuthority.class.getName(),
                SecurityStore.findConfiguredAuthorizationAuthority());
    }
}
