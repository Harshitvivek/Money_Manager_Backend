# Staged Deployment and Release Runbook

**Prepared:** 2026-12-01

**Deployment status:** Not authorized or performed. This runbook is based on
the checked-in Render/Vercel-related configuration; the live provider
dashboards and environment values were not available for inspection.

## Release gate and current status

Chunk 20 depends on Chunk 19 passing, but [the Chunk 19 report](CHUNK_19_REGRESSION.md)
records unresolved acceptance work: a final MySQL run of private projection
tests, a single seeded A/B/C plus business-persona scenario, and authenticated
browser/privacy/accessibility verification. Do not call this release-ready or
enable financial group writes until those items pass.

The backend README says prior source-exposed credentials require rotation and
that none of those operator actions has been performed by the source changes.
The operator must confirm rotation and session handling before release; this
runbook cannot verify external provider actions.

The repository contains no Render Blueprint (`render.yaml`) and no live Render
or Vercel dashboard snapshot. `vercel.json` currently rewrites `/api/v1/*` to
`https://money-manager-backend-0ep7.onrender.com/api/v1/*`. Its API rewrite is
ordered before the SPA `index.html` fallback. This confirms repository intent,
not the live domains, port, health check, secrets, or preview environment.

## Compatibility and deployment configuration

| Component | Repository value | Release requirement |
| --- | --- | --- |
| Backend | Java 21, Spring Boot 4.0.0, Maven artifact `0.0.1-SNAPSHOT` | Build and pin the exact backend commit that contains the required API and additive migrations. |
| Frontend | React 19, Vite 7, package version `0.0.0` | Build and pin the matching frontend commit; set `VITE_API_BASE_URL=/api/v1` at build time. |
| Financial contract | Backend advertises `financialContract: 2`; frontend sends `X-Financial-Contract: 2` | Test the exact backend/frontend pair. Package versions do not encode cross-repository compatibility; record both immutable commit SHAs in the release record. |
| API proxy | `vercel.json` targets the Render backend above | Keep `/api/v1/:path*` before the `/(.*) -> /index.html` rewrite. Create a separate staging Vercel project/configuration whose API rewrite points only to a disposable staging backend. The checked-in production destination also applies to Vercel Preview deployments; do not use those previews for seeded financial writes. |
| Render listener | Dockerfile exposes 8080; Spring Boot binds the platform `PORT` when no `SERVER_PORT` environment override is present; otherwise the explicit `SERVER_PORT` value wins | Remove any legacy `SERVER_PORT` value from Render: Spring's environment binding for `SERVER_PORT` can override the `PORT` placeholder. The Docker image no longer sets it; Compose supplies it for local development. Verify Render's actual assigned/configured port and health-check path in its dashboard. Render documents `PORT` as the web-service listener port (commonly 10000); do not assume the Docker `EXPOSE` value configures Render's probe. See [Render port binding](https://render.com/tutorials/when-deploys-go-wrong/boot-and-port-binding). |

No minimum released semantic versions can be certified from the current
metadata. The worktrees contain changes beyond their current HEAD commits.
Deploy only a clean, reproducible pair of release builds and record the commit
SHAs, not just `0.0.1-SNAPSHOT` / `0.0.0`.

The minimum technical compatibility floor is a backend that advertises
`financialContract: 2`, supports the required Groups APIs and migrations
through `V18`, and a frontend built for contract 2 with capability-gated group
flows, durable financial-operation recovery, and the prompt-based service
worker update. This is a contract floor, not a released version number; test
and pin the exact frontend/backend SHA pair.

## Verification results and remaining blockers

| Check | Result | Scope / limitation |
| --- | --- | --- |
| Backend `MoneyManagerApplicationTests` + `AuthenticationTests` | **Passed: 25 tests** | Ran after the `application.properties` `PORT` change; does not prove the live Render port or provider routing. |
| Backend `mvn -B -ntp -DskipTests package` | **Passed** | Current source. Maven printed a non-fatal 401 while checking Flyway plugin metadata; packaging completed using available dependencies. |
| `PORT` binding smoke on disposable H2 | **Passed: HTTP 200 on port 18083** | Started with `PORT=18083`, `SERVER_PORT` unset, H2 datasource and migrations disabled; confirmed the listener and stopped the test process. Does not verify Render dashboard configuration. |
| Backend full H2 suite | **Previously passed: 228 tests** | Recorded by Chunk 19 before this runbook/config-only change; not rerun in this Chunk 20 pass. |
| Frontend tests, lint and build | **Previously passed: 97 tests; lint/build passed** | Recorded by Chunk 19. Chunk 20 changed frontend documentation only; not rerun. |
| Disposable MySQL migration/legacy-data checks | **Previously passed: 5 tests** | Recorded before the final projection fix. |
| Disposable MySQL lifecycle/concurrency/idempotency checks | **Previously passed: 87 tests** | Also before the final projection fix; final projection/MySQL rerun is still required. |
| Browser checks | **Partial only** | Anonymous login page at 360/768/1280px and basic keyboard focus were checked. Authenticated group/privacy/accessibility and full mobile flows remain outstanding. |
| Compose config validation | **Not run** | Docker CLI is unavailable in this environment. |
| Live Render/Vercel configuration, production smoke and backup restore | **Not run** | Provider dashboard access was unavailable; no deployment or production request was made. |

These results do not satisfy Chunk 19. In particular, do not treat the earlier
MySQL tests as validation of the final projection fix.

## Environment and secret checklist

Set values in the Render service's secret/environment settings and Vercel's
build settings; never put secret values in Git, Vite variables, logs, or this
runbook.

### Backend runtime

Required:

- `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`: production MySQL connection and
  least-privilege application account. Keep root credentials separate.
- `JWT_SECRET`: independent cryptographically random signing key meeting the
  backend's configured validation rules.
- `PORT`: Render-assigned listener port. The application uses it before
  the 8080 application fallback. Remove `SERVER_PORT` from the Render
  environment: its relaxed environment binding can directly override
  `server.port` and prevent the application property from selecting `PORT`.
  The Docker Compose setup still sets `SERVER_PORT` for local development.
- `FRONTEND_ALLOWED_ORIGINS`: exact HTTPS production frontend origin(s),
  comma-separated; never use `*` with credentials.

Check and remove unintended higher-precedence overrides before startup:
`SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`,
`SPRING_DATASOURCE_PASSWORD`, and `APP_JWT_SECRET` can override the
corresponding `DB_*` / `JWT_SECRET` settings. Do not configure conflicting
values.

Other non-secret runtime settings to review explicitly:

- `JWT_ACCESS_TOKEN_EXPIRY` and `JWT_REFRESH_TOKEN_EXPIRY` (default `24h`);
  confirm the intended values before rollout.
- `PHONE_DEFAULT_REGION`, `PENDING_REGISTRATION_EXPIRY`,
  `OTP_RESEND_COOLDOWN`, `OTP_REQUEST_WINDOW`, `OTP_MAX_REQUESTS`.
- `GROUP_ACTIVATION_WINDOW`, `GROUP_ACTIVATION_MAX_ATTEMPTS`,
  `GROUP_LOOKUP_WINDOW`, `GROUP_LOOKUP_MAX_REQUESTS`,
  `GROUP_INVITE_LINK_WINDOW`, `GROUP_INVITE_LINK_MAX_REQUESTS`.
- `APP_LOG_LEVEL`.
- `STORAGE_PROVIDER` / `STORAGE_LOCATION` are placeholders, not a configured
  production upload service.
- `MYSQL_ROOT_PASSWORD` is needed only for a self-managed Compose database;
  it is not the Render application's database credential.

OTP is disabled by default (`OTP_ENABLED=false`). Keep it disabled unless the
operator separately approves the migration/verification plan. If enabled,
set a separate `OTP_HASH_SECRET`, choose the intended `SMS_PROVIDER`, and
configure `SMS_API_KEY` for Textbelt or `SMS_ENDPOINT` plus its key for the
HTTP adapter. Group invitations are in-app and require no notification
provider.

### Feature gates

All new group gates default to `false`. Preserve the existing
`FEATURE_PERSONAL_OPERATIONS` value; do not change unrelated functionality
during rollout.

| Variable | Use and enablement rule |
| --- | --- |
| `FEATURE_GROUP_IDENTITY` | Group identity activation and exact lookup. First group gate to verify in staging. |
| `FEATURE_GROUP_MEMBERSHIP` | Group creation, invites and membership lifecycle; requires identity. |
| `FEATURE_GROUP_SHARED_EXPENSES` | Shared expense posting; requires identity and membership, and must be enabled only with working settlements. |
| `FEATURE_GROUP_BUSINESS_EXPENSES` | Business claims; requires identity and membership, and must be enabled only with working reimbursements/settlements. |
| `FEATURE_GROUP_SETTLEMENTS` | Counterpart-confirmed settlements and compensation; requires identity and membership. Enable before either expense-posting gate. |
| `FEATURE_GROUP_PERSONAL_PROJECTION` | The **entire** private projection/reconciliation surface: later imports, revisions, receipts and compensation. Keep false until the full Chunk 16–17 lifecycle and Chunk 19 privacy/recovery tests pass together. Do not enable this single gate to expose only a subset of linking actions. |
| `GROUP_REPORTS_ENABLED` | Group reports and activity; requires identity and membership and verified aggregate/privacy tests. |

`FEATURE_GROUP_PERSONAL_PROJECTION` is now explicit in `.env.example` and is
forwarded by Docker Compose. The backend capability is controlled by this
single gate; its production value must remain false while the dependent
end-to-end verification is incomplete.

### Frontend

- Production Vercel build: `VITE_API_BASE_URL=/api/v1`; do not set a full
  cross-origin API URL or any secret.
- The Vercel rewrite destination is currently hard-coded to production, so a
  separate staging project/config must be reviewed before any seeded tests.
- Confirm HTTPS for the Vercel domain and HTTPS to Render. The backend uses
  Secure, HttpOnly, host-only CSRF/refresh cookies with `SameSite=None`.

## Backup, migration and schema plan

1. Before rollout, take a provider-native consistent MySQL backup/snapshot and
   verify that it can be restored into a separate isolated database. Confirm
   point-in-time recovery/retention and available disk capacity. Never use
   real user records as the seeded financial test dataset; use synthetic
   accounts or an approved sanitized migration copy.
2. Record the current MySQL version, database size, `flyway_schema_history`,
   active application version, and any failed migration state. Verify MySQL
   8.0.16 or later; the application relies on enforced check constraints.
3. Apply migrations through Flyway on the backend's first startup
   (`spring.flyway.enabled=true`; Hibernate is `ddl-auto=validate`). Do not run
   ad-hoc DDL, `flyway clean`, destructive down-SQL, or manual table drops.
   Ensure the deployment has one controlled migration runner and wait for
   Flyway validation/migration completion before sending traffic.
4. The repository currently contains migrations through `V18`. Important
   release considerations include the `V11` Java migration for immutable
   group references, `V14` business-entity backfill, and `V18` creation of
   five report indexes on group expenses, settlement receipts and
   compensations. Index creation consumes disk and may hold locks depending on
   MySQL version, table size and DDL algorithm.
5. No production-sized migration duration has been measured. Time the exact
   migration set on a staging restore with representative row counts and the
   target MySQL version; record elapsed time, lock impact, disk use, app
   startup and replica lag. Do not estimate production duration from H2 or an
   empty database. If staging duration or lock impact is unacceptable, stop
   and plan an approved online-index/migration strategy before production.

Migrations are additive; rollback means keeping the schema and data. Never
attempt to reverse committed group history by deleting tables or restoring an
old database over newer financial writes.

## Staged rollout

### 0. Close release blockers

- Complete the outstanding Chunk 19 items in
  [CHUNK_19_REGRESSION.md](CHUNK_19_REGRESSION.md), including the final
  MySQL projection run, cohesive multi-user seed, and authenticated browser
  checks.
- Confirm operator credential rotation, session invalidation plan, actual
  Render port/health settings, Vercel production/preview variables, and
  separate staging routing.
- Build and record exact commit SHAs for the backend and frontend pair.

### 1. Isolated staging rehearsal

- Use a separate Render staging service/database and a separate Vercel
  staging project/rewrite. Verify the staging `/api/v1` path points only to
  that staging backend.
- Restore only an approved sanitized database copy for migration testing;
  use synthetic disposable accounts for financial scenarios.
- Deploy the backend first with all group gates false. Confirm migrations,
  schema validation, health check, logs and rollback plan.
- Deploy the compatible frontend with `VITE_API_BASE_URL=/api/v1`. Verify
  API rewrites take priority over the SPA fallback and direct invite links
  load the app shell without exposing invite tokens in logs or analytics.
- Run the full A/B/C and business owner/admin/employee scenario, including
  exact splits, corrections, settlements, private projection/reconciliation,
  idempotent retry, removed-member visibility and failure recovery.

### 2. Production backend, gates closed

- Take/verify the production backup and confirm a rollback owner is available.
- Deploy the additive backend with group feature gates false. The backend
  serves API on the verified Render `PORT`; configure Render's health check
  to `/api/v1/health`.
- Wait for successful Flyway validation and migrations, then perform only
  read-only smoke checks. Do not create a group, invite, expense, settlement,
  account link, or test financial record in production without explicit
  authorization and a specifically designated disposable test account.

### 3. Compatible frontend

- Set Vercel production `VITE_API_BASE_URL=/api/v1`, build, and deploy the
  compatible frontend. Keep the existing API rewrite before the catch-all
  SPA rewrite.
- Verify the home page and invite deep-link paths return the SPA, while
  `/api/v1/*` returns backend JSON and never `index.html`.
- Keep group gates off until the staging release matrix passes. The Groups UI
  must remain hidden when `groupIdentity` is false.

### 4. Enable features in controlled stages

1. Enable identity, then membership, and verify activation, targeted invites,
   join-link consent, roles, removal/readmission and archive/restore.
2. Enable settlements before either expense-posting gate. Verify confirmed
   receipts and compensation, including former-member access and business
   representative rules.
3. Enable one expense type at a time (`FEATURE_GROUP_SHARED_EXPENSES`, then
   `FEATURE_GROUP_BUSINESS_EXPENSES`) and run its staging-only seeded
   financial checks. Do not enable a posting gate without its settlement
   path.
4. Enable `GROUP_REPORTS_ENABLED` only after report totals, date semantics and
   role visibility are verified.
5. Enable `FEATURE_GROUP_PERSONAL_PROJECTION` last and only after the complete
   projection lifecycle passes: initial and late import, own/nonpayer
   consent, corrections, settlements/compensations, stale revision,
   insufficient-account recovery, retry and privacy tests. This gate reveals
   the full projection capability; do not turn it on for partial rollout.

## HTTP, cookies, caching and recovery verification

### Staging checks (use only disposable accounts/data)

- HTTPS certificate and same-origin Vercel `/api/v1` proxy reach the intended
  Render staging service.
- `GET /api/v1/health` returns JSON `200`; after authenticating with a
  disposable staging account, `/api/v1/capabilities` matches the staged
  flags.
- `GET /api/v1/auth/csrf` sets the Secure, HttpOnly, host-only CSRF cookie and
  returns the CSRF token. Login, refresh, logout and logout-all send the
  cookie plus `X-CSRF-TOKEN`; verify refresh rotation and logout revocation.
  Never log or paste cookie values.
- Direct cross-origin CORS preflight (if used) returns the exact
  `FRONTEND_ALLOWED_ORIGINS` origin, credentials enabled, and the required
  headers (`Authorization`, `Content-Type`, `Accept`, `X-CSRF-TOKEN`,
  `Idempotency-Key`, `X-Financial-Contract`). No wildcard origin.
- Verify API/private responses carry non-cacheable headers in the actual
  Vercel-to-Render path. The service worker precaches only static app assets,
  has no API runtime cache, and excludes `/api/` from SPA navigation fallback.
  The Vercel service-worker file is revalidated (`max-age=0,
  must-revalidate`).
- Verify an ambiguous financial write retries with the original
  `Idempotency-Key` and exact payload; same-key replay returns the original
  result and changed-payload reuse conflicts. Do not generate a new key to
  clear an unknown outcome.
- With an unsaved financial form open, deploy a new service-worker version:
  no automatic reload/data loss; the update prompt must wait until the user
  saves or cancels. After upgrade, verify pending legacy writes still appear
  in durable recovery and use their original key.
- Verify an invitation deep link survives login/activation via an internal
  return path; test expired/revoked links. Do not expose bearer invite codes
  in logs, tickets or analytics.

These are required staging checks, not claims that the current production
deployment has passed them. The repository's H2/auth tests cover cookie
attributes and auth contracts, but production proxy/CORS/cookie behavior has
not been verified from provider dashboards.

### Production smoke (read-only by default)

- `GET https://<vercel-production-domain>/api/v1/health`: expect JSON `200`
  from the API rewrite.
- Verify trusted HTTPS, the route order, and (where applicable) an OPTIONS
  preflight without sending user data.
- Do not log in as a real user, open private records, or issue financial
  mutations as a smoke test. Any production login/write check needs a
  specifically designated disposable test account and explicit operator
  authorization. Seeded end-to-end checks belong in staging.

## Monitoring, support and rollback

- Monitor Render startup/Flyway logs, health-check failures, latency, 4xx/5xx,
  database connection/lock/space/replica metrics, CORS failures,
  idempotency conflicts and reconciliation backlog. Correlate with
  `X-Request-Id`; request logging records route templates/status/duration,
  not request bodies, query strings or header values. Keep logs at `INFO`
  unless a time-limited, approved diagnostic requires more detail.
- For an unresolved write, preserve the pending browser operation and retry
  only with its original idempotency key and payload. Reconcile the server
  response before asking the user to start a new operation.
- For expired/revoked invitations, the owner/admin issues or rotates a link;
  never ask support to retrieve a stored bearer token. Invite links expire
  after seven days.
- Before any group financial data exists, the backend/frontend can return to
  the last known compatible pair while retaining additive schema.
- After group writes or projections exist, do **not** roll the backend back
  to a version that cannot read those records. Prefer a rollback to the last
  group-compatible frontend while keeping the compatible backend/schema.
  Disable new expense posting if needed, but keep settlement and projection
  reconciliation available for existing obligations/backlog. Do not disable
  the projection gate while unresolved reconciliation items require it.
  If a feature must be hidden while preserving settlement/reconciliation,
  use a verified compatible frontend/backend policy; do not improvise by
  dropping tables or discarding queued writes.

## Operator action list

- [ ] Complete Chunk 19 blockers; its dependency is currently **not satisfied**.
- [ ] Confirm rotation of every previously exposed credential, session
      handling, and Git-history incident review; none is confirmed here.
- [ ] Verify Render's active service port, health-check path, database,
      environment overrides, TLS and backup/restore.
- [ ] Create/verify isolated staging Render and Vercel routing; Preview must
      not point at production for seeded checks.
- [ ] Review exact production `FRONTEND_ALLOWED_ORIGINS` and Vercel
      `VITE_API_BASE_URL`.
- [ ] Record matching immutable backend/frontend release SHAs and final test
      matrix.
- [ ] Obtain explicit deployment authorization before any deploy, push or
      merge. No deployment action was taken for this runbook.
