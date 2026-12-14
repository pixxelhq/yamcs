# Decisions and assumptions

Format and rules: [CONTRIBUTING.md](../CONTRIBUTING.md#docs).

## Contents

- [Mission naming in tracked files](#mission-naming-in-tracked-files)
- [Keycloak authorization](#keycloak-authorization)

## Mission naming in tracked files

| ID | Assumption | Why | Affects | Status | Owner |
| --- | --- | --- | --- | --- | --- |
| DOC-1 | Tracked files refer to the mission, its MDB tooling, and its requirements repo with generic terms ("the mission", "mission profile", "mission defaults", "MDBs generated with the mission tooling", "a separate mission repo"). The real names live in the gitignored `CLAUDE.local.md`. | Keep mission-specific names out of the fork's tracked content. | `CONTRIBUTING.md`, `AGENTS.md`, `pus_analysis/*.md` | Confirmed 2026-11-27 | nikhil-pixxel |

## Keycloak authorization

| ID | Assumption | Why | Affects | Status | Owner |
| --- | --- | --- | --- | --- | --- |
| KC-1 | Mission Database names start with `/<mission>/<node>/<subsystem>/`, where the mission, node and subsystem are named as the Keycloak groups `/missions/<mission>/<node>` and `/disciplines/<subsystem>`. | The `{granted}` and `{discipline}` placeholders expand to patterns of that shape. | `KeycloakAccess.expand`, Keycloak role attributes | Assumed | Swarup Nataraj |
| KC-2 | While a `KeycloakAuthModule` is configured, `roles.yaml` must define no roles, and Yamcs does not start if it does. | Roles granted at sign-in are resolved against `roles.yaml` by name, so a role of the same name would mix two sources of privileges. | `SecurityStore` start-up | Assumed | Swarup Nataraj |
| KC-3 | `yamcsadmin users` refuses role and superuser edits too, not only the HTTP API and web UI. Users that sign in with a password stored in Yamcs keep the superuser attribute they had before. | Local role edits are to be disabled entirely while Keycloak manages access. A stored superuser remains a way in when Keycloak is down. | `UsersCli`, `SecurityStore.login` | Assumed | Swarup Nataraj |
| KC-4 | If the role attributes cannot be read from Keycloak, sign-in fails for everyone but superusers. | Granting from an outdated copy could keep privileges that were removed. The token endpoint of the same Keycloak has just answered, so a failure is a configuration error to fix. | `KeycloakRoleAttributes` | Assumed | Swarup Nataraj |
| KC-5 | Roles and privileges are evaluated at sign-in only, not at token refresh. | Matches how other AuthModules work; signing a user out in Keycloak ends their Yamcs sessions through back-channel logout. | `KeycloakAuthModule` | Assumed | Swarup Nataraj |
| KC-6 | With several roles clients, roles of the first keep their names and roles of the others are named `<client>/<role>`; only a role of the first makes a superuser. | Shared roles keep the names they had with one client, a mission client may reuse a shared role's name without merging the two, and a mission client cannot make superusers. | `KeycloakAccess.rolePrefix`, `KeycloakAdminClient` | Assumed | Swarup Nataraj |
| KC-7 | Keycloak puts a client's own client roles in that client's access tokens even with *Full scope allowed* off, so a mission's roles on its own Yamcs client need no scope mapping. | Checked on Keycloak 26.8.2: a client with *Full scope allowed* off and no scope mapping for its own roles still put its role in `resource_access.<client>.roles` of an example access token, and its service account read that role's attributes through the admin API. | Keycloak setup of mission clients | Confirmed 2026-12-09 | Swarup Nataraj |
| KC-8 | On Keycloak, revoking a client's refresh token (RFC 7009) takes only that client out of the Keycloak session, ends the session only when no other client is left in it, and sends no back-channel logout to the revoking client. | Keycloak sessions are shared by every application of the realm in a browser; ending one on sign-out signed users out of the other applications too. `KeycloakAuthModule` therefore defaults `endSessionOnLogout` to `false`. Not yet checked on a live realm. | `OpenIDAuthModule.revokeRefreshToken`, `KeycloakAuthModule` default | Assumed | Swarup Nataraj |
| KC-9 | After a sign-out, or a session ended by the OpenID server, the next sign-in must ask for credentials, even though another application keeps the Keycloak session alive. With `prompt=login`, Keycloak re-authenticates an existing session as the same user only, and refuses another user. | Being able to get back in without credentials after signing out was reported as wrong. `prompt=login` keeps the other applications signed in, which ending the Keycloak session would not. Keycloak was seen to pass `prompt=login` on to Google; the same-user rule is from Keycloak's behaviour, not yet checked on a live realm. | `AuthService.redirectToLogin` (web) | Assumed | Swarup Nataraj |
