# Keycloak Microsoft Graph API User Federation

Keycloak user storage provider for allowing user federation via the Microsoft Graph API.

To make Keycloak recognize the user storage provider the src/main/resources/META-INF folder and its content is required.

## Build

Requirements are Maven (verified 3.6.3) and Java (verified openjdk 1.8.0_322).

To build a .jar file that can be used in Keycloak run the following command

```bash
mvn clean package
```

## Deploy

To deploy the user storage provider in Keycloak copy the .jar file into the `/opt/keycloak/providers` folder.

When deploying to Docker, copy the file before running `kc.sh build` in the Docker file.

## Adoreal fork

Branch `adoreal/26.7.4`, built against Keycloak 26.7.4. Every option defaults to the
upstream behaviour:

| Key | Default | Adoreal sets | Effect |
|---|---|---|---|
| `removeMissingUsers` | `true` | `false` | A user missing from the directory is **disabled and signed out** instead of deleted; groups and history are kept. |
| `importUpnDomains` | empty | `adoreal.com` | Only **Member** accounts whose UPN or mail is on a listed domain are imported; guests and other domains are skipped. Applies to the group-members path and the all-users path. |
| `validateAuthority` | `true` | `true` | OFF skips Microsoft's instance discovery and authority validation, for a private or test authority. Used by adoreal-keycloak's integration tests against a stub. |
| `syncErrorEmail` | empty | empty | Where a failing sync is reported by mail. Upstream mailed its own address; empty now sends nothing (the admin event and the server log remain). |
| `disableLimitPercent`, `disableLimitFloor` | empty | - | A sync changes nobody when it would disable or remove more than this percentage of the users it manages **and** more people than this number. Set both or neither; empty means no limit. An example is `10` and `5`. To let a correct answer through, raise the limit for one sync and then set it back. |

These rules have no option:

- **A bad answer changes nobody.** The sync stops before its first write when a page or the existing users cannot be
  read, or when the answer holds no person to import. The full sync and the changed-users sync both read the whole
  directory. A refused sync logs an error and records `sync-error`, with the number of people when both were read.
- **A person is matched by the Microsoft object id.** The id is stored in the user attribute `microsoftObjectId`. A user
  with no stored id is matched by username with the sign-in name, then by email. The username follows the Microsoft
  email. The `sync-finished` event holds the number of linked users with no stored id.
- **An unsafe match is refused and counted as one failure.** That is a user with the id of another person, a user that
  two people match, two users with one id, a user of another provider, a disabled user with no stored id, or a person
  with no id. When the account of a refused person is off, each linked user with its id is disabled. To let a person
  back in to a disabled user with no stored id, first check that the user belongs to the same person, and then enable
  it by hand. The next sync stores the id.
- **A username or email that another user has does not stop a disable.** The person counts as one failure. The
  disable, the stored id and the groups are written first, and they stay. The names, the phone number and a new enable
  wait until the address is free.

`allowUpdateUpnDomains` lets the sync take over a user that is not linked to it. The username or the email that matches
must itself be on a listed domain. Before the first sync, know that:

- The first sync renames each user whose username is not the Microsoft email.
- Only administrators may write `microsoftObjectId`. Declare it in the user profile with edit permission for `admin` only.
- Takeover is only for a realm where users cannot change their own email or username. Otherwise a user can claim the
  account of another person.

Build and test: `mvn -B package` (Java 17, Maven 3.9); the shaded jar is `target/msg-api-user-federation-<version>.jar`.
Unit tests: `AdorealPatchesTest`, `SyncLimitTest`, `UserMatchingTest`. Upstream: https://github.com/RiskManagementGroup/keycloak-msg-api-user-federation
