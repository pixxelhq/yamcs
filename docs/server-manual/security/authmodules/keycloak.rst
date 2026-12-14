Keycloak AuthModule
===================

This AuthModule signs users in through Keycloak, like the :doc:`openid`, and also takes their roles and privileges from Keycloak. Yamcs then has a single place where access is managed: the Keycloak admin console.

It is meant for deployments where each mission has its own Yamcs server, and the same Keycloak realm serves several missions and applications:

* A user may sign in if they hold the superuser role, or belong to the group of the mission (``/missions/<mission>``) or one of its node groups (``/missions/<mission>/<node>``).
* Yamcs roles are client roles of one Keycloak client (``yamcs`` by default), shared by every mission. A deployment may also read roles from a client of its own, for restrictions that name the mission's commands and packets (see `Mission Roles`_). The privileges of a role are its **attributes**, with the same keys as :file:`etc/roles.yaml`.
* Object privilege patterns may use placeholders, so that the same role grants each user only their part of the mission.

While this AuthModule is configured, roles, privileges and the superuser attribute cannot be edited in Yamcs (see `Local Edits`_).


Class Name
----------

:javadoc:`org.yamcs.security.KeycloakAuthModule`


Configuration Options
---------------------

All options of the :doc:`openid` apply. In addition:

issuer (string)
    **Required.** The issuer of the Keycloak realm, for example ``https://keycloak.example.com/realms/myrealm``.

mission (string)
    **Required.** The mission of this Yamcs server: the name of its group under ``/missions``. Object privilege placeholders expand to paths that start with ``/<mission>/``, so this is also the name of the root space system of the Mission Database.

rolesClient (string or list of strings)
    The Keycloak clients that hold the Yamcs roles. Default: ``yamcs``. With a list, roles of the first client keep their names, and roles of the others are named ``<client>/<role>``. See `Mission Roles`_.

superuserRole (string)
    The client role of the first ``rolesClient`` that makes a user a superuser. Default: ``superuser``.

adminUrl (string)
    The admin API of the realm. Default: derived from ``issuer``, ``<base>/realms/<realm>`` becomes ``<base>/admin/realms/<realm>``.

endSessionOnLogout (boolean)
    As for the `OpenID AuthModule <openid.html>`_, but with a default of ``false``: signing out of Yamcs revokes only Yamcs's own refresh token, and the Keycloak session, which other applications of the realm share, stays (see `Signing Out of Yamcs Only <openid.html#signing-out-of-yamcs-only>`_). Set ``true`` to end the Keycloak session, and every application in it, when a user signs out of Yamcs.

    Default: ``false``

rolesMaxAge (integer)
    How long, in seconds, Yamcs keeps the role attributes it read from Keycloak before reading them again at the next sign-in. Default: ``60``.


Roles and Privileges
--------------------

At sign-in, Yamcs reads the user's roles from the access token: the client roles of each ``rolesClient``, in ``resource_access.<client>.roles``. Keycloak has already expanded composite roles, so a role that bundles others grants all of them.

The privileges of each role are its attributes, read through the Keycloak admin API:

* ``System``: the names of system privileges, for example ``ReadEvents``.
* Any object privilege type (``Command``, ``ReadParameter``, ``WriteParameter``, ``ReadPacket``, ``CommandHistory``, ``Stream``, ``ReadAlgorithm``, ``ReadBucket``, ``ManageBucket``): object patterns, as regular expressions.

An attribute with another key grants nothing; Yamcs logs a warning. So does an object pattern that is not a valid regular expression.

Object patterns may use these placeholders. They expand from the user's groups, for the configured ``mission``:

``{granted}``
    ``/<mission>/.*`` for a member of ``/missions/<mission>``. For a member of node groups only, ``/<mission>/<node>/.*`` for each node.

``{discipline}``
    For each discipline group ``/disciplines/<discipline>`` of the user: ``/<mission>/[^/]+/<discipline>/.*`` for a member of ``/missions/<mission>``, or ``/<mission>/<node>/<discipline>/.*`` for each node group.

Group names are matched literally. A placeholder with nothing to expand grants nothing. For example, with mission ``demo``, a role with attribute ``Command: {discipline}`` allows a member of ``/missions/demo`` and ``/disciplines/AOCS`` to send the commands under ``/demo/<any node>/AOCS/``, and nothing else.

Privileges are evaluated when the user signs in. A change in Keycloak applies at the user's next sign-in. To apply it at once, sign the user out in Keycloak: Yamcs then ends the user's sessions through `Back-channel Logout <openid.html#back-channel-logout>`_.

If Yamcs cannot read the role attributes from Keycloak, sign-in fails for everyone but superusers. Yamcs does not grant privileges from an outdated copy.


Mission Roles
-------------

Roles of the shared client mean the same in every mission: they name no mission, and placeholders fill it in. A restriction that names one mission's commands or packets belongs to that mission instead. List the mission's own client after the shared one:

.. code-block:: yaml

    rolesClient: [yamcs, yamcs-demo]

The roles of ``yamcs-demo`` are then Yamcs roles of this deployment too, named ``yamcs-demo/<role>``, so that a role of the same name in both clients stays two roles. A user's privileges are those of all their roles together. For example, a role ``fire-operator`` of client ``yamcs-demo`` with attribute ``Command: /demo/PAYLOAD/FIRE`` lets its holders send that one command, on top of their shared roles.

Privileges only add up: no role takes away what another grants. To keep a command from holders of a broad role, narrow that role's pattern, for example ``Command: (?!.*/FIRE$){granted}``, and grant the command back through a mission role.

Only a role of the first client makes a superuser. The admin API is read with the service account of ``clientId``, whose ``view-clients`` role covers every client.


Local Edits
-----------

While this AuthModule is configured, Yamcs refuses to edit roles, privileges and the superuser attribute:

* The HTTP API refuses to change the superuser attribute or the roles of a user. Other attributes, such as the display name, can still be edited.
* The web interface shows them read-only, and says where they are managed.
* ``yamcsadmin users`` refuses ``add-role``, ``remove-role``, ``create --superuser`` and ``update --superuser``.
* :file:`etc/roles.yaml` must not define roles. Yamcs does not start if it does.

At each sign-in through Keycloak, Yamcs drops the roles and superuser attribute stored for the user in its own directory, and asks no other AuthModule for privileges. Users that sign in with a password stored in Yamcs keep the superuser attribute they had before Keycloak was configured. To change it, remove this AuthModule from :file:`etc/security.yaml` for as long as it takes.


Keycloak Setup
--------------

In the realm:

* Groups ``/missions/<mission>``, with a subgroup per node, and ``/disciplines/<discipline>``.
* A client ``yamcs`` (``rolesClient``), without any sign-in flow, holding the Yamcs roles as client roles. Edit the privileges of a role under *Clients* → *yamcs* → *Roles* → (role) → *Attributes*. Assign roles to users through groups.

For each mission's Yamcs server, a confidential client, for example ``yamcs-demo``:

* *Client authentication* on, *Standard flow* on, *Service accounts roles* on. The valid redirect URI is the Yamcs URL followed by ``/*``.
* *Logout settings*: as described under `Back-channel Logout <openid.html#back-channel-logout>`_.
* A *Group Membership* mapper with claim name ``groups`` and *Full group path* on, added to the access token.
* The client scope ``kc-admin-api`` as a default client scope. Keycloak only accepts admin API tokens whose audience is the admin API.
* In its dedicated scope, *Full scope allowed* off, and every role of client ``yamcs`` plus the ``realm-management`` role ``view-clients`` assigned. A Yamcs role added later must be added here too.
* For `Mission Roles`_ held by this client itself: its own client roles. Keycloak puts a client's own roles in its tokens without a scope mapping. Assign them to users through groups, as the shared roles.
* *Service account roles*: the ``realm-management`` role ``view-clients``. Yamcs reads the role attributes as this service account.


Example
-------

.. code-block:: yaml

    authModules:
      - class: org.yamcs.security.KeycloakAuthModule
        args:
          issuer: https://keycloak.example.com/realms/myrealm
          clientId: yamcs-demo
          clientSecret: ${env.YAMCS_CLIENT_SECRET}
          mission: demo

Roles of client ``yamcs``, with their attributes:

.. list-table::
    :header-rows: 1
    :widths: 20 80

    * - Role
      - Attributes
    * - ``superuser``
      - none
    * - ``viewer``
      - ``System``: ``GetMissionDatabase``, ``ReadEvents``, ``ReadAlarms``, ``ReadCommandHistory``.
        ``ReadParameter``, ``ReadPacket``, ``CommandHistory``: ``{granted}``
    * - ``subsystem-commander``
      - Composite of ``viewer``. ``Command``: ``{discipline}``
    * - ``commander``
      - Composite of ``viewer``. ``System``: ``ControlCommandQueue``. ``Command``: ``{granted}``
