# OAuth 2.0 / OIDC with Keycloak (opt-in)

SyncSpace ships with local email/password auth (BCrypt + JWT access/refresh,
see `docs/api-contracts.md`). This document describes the **opt-in** OIDC
path: Keycloak as identity provider, the backend as an OAuth2 resource
server. Nothing here changes the default stack — without the profile and
the compose profile below, behaviour is exactly as before.

## What is wired

| Piece | Where |
| --- | --- |
| Keycloak service (compose profile `oidc`, port 8081) | `infrastructure/docker-compose.yml` |
| Realm `syncspace` import (clients, roles, claim mapper) | `infrastructure/keycloak/syncspace-realm.json` |
| Backend resource-server config (profile `oidc`) | `backend/src/main/resources/application-oidc.yml`, `SecurityConfig` |
| Token → principal mapping | `OidcJwtAuthenticationConverter` (+ unit tests) |

## Run it

```bash
# 1. Start the stack with Keycloak
docker compose -f infrastructure/docker-compose.yml --profile oidc up --build

# 2. Enable the backend profile (in .env or the shell)
SPRING_PROFILES_ACTIVE=dev,oidc
```

Keycloak admin console: <http://localhost:8081> (dev defaults
`admin` / `admin-dev-only` — override `KEYCLOAK_ADMIN_PASSWORD` anywhere
beyond a laptop). The `syncspace` realm is imported on first start from
`infrastructure/keycloak/`; the import only runs against an empty
Keycloak data volume, so editing the JSON later means re-importing or
changing the realm in the console.

## Flow (Authorization Code + PKCE)

1. The Angular app (public client `syncspace-frontend`, PKCE S256) redirects
   to `http://localhost:8081/realms/syncspace/protocol/openid-connect/auth`
   with `response_type=code`, `scope=openid profile email`.
2. Keycloak authenticates the user and redirects back with a code; the app
   exchanges it at `.../protocol/openid-connect/token` with the PKCE verifier.
3. The app calls the API with `Authorization: Bearer <access token>` exactly
   as it does with a local JWT.
4. The backend validates the token signature against Keycloak's JWKS
   (`OIDC_JWK_SET_URI`, fetched over the compose network) and the `iss`
   claim against `OIDC_ISSUER_URI` (the browser-facing issuer). The local
   JWT filter ignores tokens it cannot parse, so local and OIDC tokens
   coexist on the same endpoints.

> Frontend note: the Angular login page still uses the local
> `/api/v1/auth/login` flow. Wiring the redirect/PKCE dance into the
> frontend (e.g. `angular-oauth2-oidc`) is the remaining step to make
> Keycloak the browser login; the backend + realm side is complete and
> testable with any OIDC client (curl + a direct token request against a
> test user, Postman, etc.).

## Identity mapping — read this before enabling

Controllers take `@AuthenticationPrincipal UUID userId`. For OIDC tokens,
`OidcJwtAuthenticationConverter` resolves that UUID from, in order:

1. the `syncspace_user_id` claim — the realm import defines a protocol
   mapper that copies the Keycloak **user attribute** `syncspace_user_id`
   into the access token. Set that attribute to the user's SyncSpace
   `users.id` (register locally first, then copy the id), or
2. the `sub` claim, if it parses as a UUID.

A token with neither authenticates with no principal/authorities and is
rejected by the authorization rules. Realm roles become authorities:
`workspace-admin` → `ROLE_WORKSPACE_ADMIN`, plus `ROLE_USER` always.
Workspace membership/roles in PostgreSQL remain the authorization source
of truth — Keycloak roles do not grant workspace access by themselves.

## Configuration

| Variable | Default | Meaning |
| --- | --- | --- |
| `KEYCLOAK_PORT` | `8081` | Host port for Keycloak |
| `KEYCLOAK_ADMIN` / `KEYCLOAK_ADMIN_PASSWORD` | `admin` / `admin-dev-only` | Bootstrap admin (dev only) |
| `OIDC_ISSUER_URI` | `http://localhost:8081/realms/syncspace` | Expected `iss` claim |
| `OIDC_JWK_SET_URI` | internal compose JWKS URL | Where the backend fetches signing keys |
| `SPRING_PROFILES_ACTIVE` | `dev` | Add `oidc` to accept Keycloak tokens |

The confidential client `syncspace-backend` (service account, for future
Keycloak Admin API calls) ships with the dev secret `change-me-dev-only`
in the realm import — rotate it in the console for any shared deployment.

## Verification status

Verified in the build VM: compose YAML parses with the `oidc` profile
service; realm JSON parses; backend compiles and the converter unit tests
pass. **Not verified here:** a live Keycloak boot / token round-trip —
Docker containers cannot run in the build VM, so
`docker compose --profile oidc up` must be exercised on a developer
machine before claiming the OIDC login works end to end.
