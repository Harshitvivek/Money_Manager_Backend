# API Inventory

The [payments on behalf and groups specification v1](PAYMENTS_AND_GROUPS_SPEC_V1.md)
describes proposed future contracts. Only the contracts listed in this inventory are implemented;
of the specification, Chunk 03 personal expense operations (below) are implemented.

All endpoints use `{"success":true|false,...,"timestamp":"ISO-8601"}` envelopes except framework-generated 404s? All application endpoints use it.

## Health
- `GET /api/v1/health` public

## Authentication
- `GET /api/v1/auth/csrf` public
- `POST /api/v1/auth/register` public, OTP disabled mode only; accepts `mobileNumber`, `password`, and `confirmPassword`, returns `201`
- `POST /api/v1/auth/register/send-otp` public
- `POST /api/v1/auth/register/verify-otp` public
- `POST /api/v1/auth/register/resend-otp` public
- `POST /api/v1/auth/login` public, CSRF required
- `POST /api/v1/auth/refresh` public, refresh cookie and CSRF required
- `POST /api/v1/auth/logout` public, refresh cookie and CSRF required
- `POST /api/v1/auth/logout-all` authenticated
- `POST /api/v1/auth/forgot-password/send-otp` public
- `POST /api/v1/auth/forgot-password/reset` public
- `POST /api/v1/auth/change-password` authenticated

Registration OTP and forgot-password routes return `404` for valid requests unless `OTP_ENABLED=true`. Login still requires CSRF and a password in either mode.

Logout-all, a successful password change and a successful password reset invalidate all existing access tokens and
refresh sessions for that user. Ordinary logout revokes only the supplied refresh session; its access token remains
valid until expiry. Access tokens issued before authentication-version support are rejected, but an unrevoked refresh
session can obtain a new versioned token. Requests already authenticated before revocation may still be in flight.

## Profile
- `GET /api/v1/users/me`
- `PUT /api/v1/users/me`

## Groups identity
- `GET /api/v1/users/me/group-identity` authenticated; always available (also while the gate is off).
- `POST /api/v1/users/me/group-identity` authenticated; optional `Idempotency-Key`; `201` first activation, `200` same-name retry.
- `POST /api/v1/group-users/lookup` authenticated, activated caller only; rate-limited.

Activation and lookup return `409 FEATURE_DISABLED` unless `FEATURE_GROUP_IDENTITY=true`. Existing users have no
identity row until they activate; registration, login and `/users/me` are unchanged.

`GroupIdentity` (`data` of GET/POST): `{"activated":true,"username":"alice_01","userCode":"U…26 chars","groupUserRef":"gu_…26 chars","displayName":"Alice"|null,"activatedAt":"…"}`.
While inactive: `{"activated":false,"username":null,"userCode":null,"groupUserRef":null,"displayName":null,"activatedAt":null}`.
`displayName` is the caller's profile display name; activation makes it visible to exact lookups.

Activation request: exactly `{"username":"Alice_01"}` (other fields → `400 VALIDATION_ERROR` naming each field).
- Username grammar `^[A-Za-z][A-Za-z0-9_]{2,29}$` (ASCII only; no spaces, trimming, hyphens or dots). It is stored
  and compared lowercase. Invalid, missing, non-string or reserved names → `400 USERNAME_INVALID` with
  `errors.username`. Reserved (case-insensitive): `admin`, `administrator`, `root`, `system`, `support`, `help`,
  `security`, `moneymanager`, `money_manager`, `api`, `null`, `undefined`, `me`, `owner`, `group`, `groups`, `user`,
  `users`, `anonymous`, `guest`, `staff`, `official`, `everyone`, `settings`.
- Taken by another user (case-insensitive) → `409 USERNAME_TAKEN`. After activation, the same normalized name
  returns `200` with the unchanged identity; any other name → `409 GROUP_IDENTITY_IMMUTABLE`.
- `userCode` is `U` + 26 uppercase Crockford-base32 characters (`0-9A-HJKMNP-TV-Z`) from 128 `SecureRandom` bits. It is
  immutable, never derived from the phone number or ID, and is a public identifier, not a credential or invite token.
- `groupUserRef` is `gu_` + 26 uppercase Crockford-base32 characters from a separate 128-bit `SecureRandom` draw. It is
  the stable, opaque reference that later invitation APIs use to target a user. It is generated at activation,
  immutable, unrelated to the numeric ID, phone number, username or user code, and is not a credential, session or
  invitation token. It is not a lookup key: lookups accept only a username or user code.
- Atomic: the user row is locked, the identity is inserted and flushed in one transaction; a unique-constraint
  collision rolls everything back. A user-code or reference collision is retried with new random values in a fresh
  transaction, at most five attempts, then `503 GROUP_IDENTITY_UNAVAILABLE` (nothing written; retry is safe).
- With `Idempotency-Key` (`[A-Za-z0-9._:-]{1,128}`), the first response (status and full body) is stored in the shared
  financial idempotency namespace (operation `GROUP_IDENTITY_ACTIVATE`) and replayed byte-for-byte; the same key with a
  different normalized username → `409 IDEMPOTENCY_PAYLOAD_MISMATCH`. Without a key, a same-name retry still returns
  `200` with the same identity.
- A not-yet-activated user may make `GROUP_ACTIVATION_MAX_ATTEMPTS` (default 10) valid-format attempts per
  `GROUP_ACTIVATION_WINDOW` (default 1h); further attempts → `429 GROUP_IDENTITY_RATE_LIMITED`. Grammar failures are
  not counted; retries after activation are not counted.

Lookup request: exactly `{"kind":"USERNAME"|"USER_CODE","value":"…"}`; other kinds/fields, or missing values → `400
VALIDATION_ERROR`. An inactive caller → `403 GROUP_IDENTITY_REQUIRED`. Each lookup by an activated caller counts toward
`GROUP_LOOKUP_MAX_REQUESTS` (default 20) per `GROUP_LOOKUP_WINDOW` (default 1m); excess → `429
GROUP_IDENTITY_RATE_LIMITED`. Matching is exact: usernames are compared lowercase, user codes must match exactly
(uppercase; no ambiguous-character substitution); there is no prefix or directory search. Found:
`{"username":"alice_01","userCode":"U…","groupUserRef":"gu_…","displayName":"Alice"|null}` — exactly these four
fields; `groupUserRef` is the opaque reference for invitation targeting. No numeric ID, mobile number, activation time,
account, balance or token is returned. Every miss (unknown, not activated, malformed or reserved value, or a
`groupUserRef` supplied as a value) returns the identical `404 GROUP_USER_NOT_FOUND` body.

## Groups membership
Lifecycle only: groups, roles, memberships, targeted invitations, invite links, group categories and an audit trail.
Shared expenses, positions and balances are documented in [Group shared expenses](#group-shared-expenses); counterpart-confirmed settlements in [Group settlements](#group-settlements).

- Gate: writes, invite-link preview and invite-link acceptance require `FEATURE_GROUP_MEMBERSHIP=true` **and**
  `FEATURE_GROUP_IDENTITY=true`; otherwise `409 FEATURE_DISABLED`. Reads stay available (they return only what the
  caller already belongs to). Capability `groupMembership` reports the combined gate.
- Creating a group, inviting, accepting/declining an invitation and using a link require an activated Groups identity
  (`403 GROUP_IDENTITY_REQUIRED`). Every user ID comes from the token; bodies never accept user IDs.
- Every request body is strict: unknown, missing or wrongly typed fields → `400 VALIDATION_ERROR` with `errors`.
- Every write takes optimistic revisions (`expectedRevision`, `expectedGroupRevision`, `expectedMemberRevision`); a
  stale value → `409 REVISION_CONFLICT`. Every successful change increments the group `revision`. Lock contention
  that cannot be resolved after three attempts → `409 GROUP_WRITE_CONFLICT` (safe to reload and retry).
- Pagination: `page` ≥ 0 (default 0), `size` 1–100 (default 20); otherwise `400 BAD_REQUEST`. Page envelope:
  `{"items":[…],"page":0,"size":20,"totalElements":n,"totalPages":n}`.
- Not-found is used for anything the caller may not know exists: a group the caller never belonged to →
  `404 GROUP_NOT_FOUND`; a membership, invitation, link or category ID from another group (or guessed) →
  `404 GROUP_MEMBER_NOT_FOUND` / `GROUP_INVITATION_NOT_FOUND` / `GROUP_CATEGORY_NOT_FOUND`. Role failures for a
  member → `403 GROUP_PERMISSION_DENIED`. Archived group writes → `409 GROUP_ARCHIVED`.

### Groups
- `GET /api/v1/groups?page=&size=` — the caller's groups (any membership status), newest membership first.
- `GET /api/v1/groups/overview?page=&size=` — the same paged memberships and ordering, with each `items` entry shaped as `{"group": GroupResponse, "netOutstanding": 0.00, "latestActivity":{"kind":"CREATED"|"CORRECTED"|"REVERSED"|"SETTLEMENT","status":"…","description":"…"|null,"createdAt":"…"}|null}`. The net is the caller's own group balance (positive is owed to them, negative is owed by them), including former memberships. It is not a settlement instruction and may net opposing obligations. Latest financial activity follows the same current/former-member visibility as the group financial feed. No personal account data is returned.
- `POST /api/v1/groups` — requires `Idempotency-Key`; body exactly `{"name":"Goa trip","description":"…"|null,"type":"SHARED_EXPENSES"|"BUSINESS_EXPENSES","currency":"INR"}`; `201`. The caller becomes the active `OWNER`. Invalid type → `400 INVALID_GROUP_TYPE`; any currency other than `INR` → `400 INVALID_CURRENCY`. Same key and body replays the stored `201`; same key, different body → `409 IDEMPOTENCY_PAYLOAD_MISMATCH`. Name 1–100 characters after trimming; description up to 500 or `null`.
- `GET /api/v1/groups/{groupId}` — any current or former member.
- `PATCH /api/v1/groups/{groupId}` — owner/admin; `{"expectedRevision":n,"name"?:"…","description"?:"…"|null}` (at least one). Type and currency are immutable (sending them → `400`).
- `POST /api/v1/groups/{groupId}/archive` — owner; `{"expectedRevision":n}`. Revokes pending invitations (already-expired ones are recorded as expired) and active links, and blocks every lifecycle write except restore. History, membership and reads stay intact. Nothing is ever hard-deleted. In a `BUSINESS_EXPENSES` group every employee with a nonzero claim balance **or a confirmed business settlement receipt that is not fully compensated** must have an active owner/admin other than themselves, otherwise `409 BUSINESS_REPRESENTATIVE_REQUIRED` (see [Group business expenses](#group-business-expenses)). Archived groups still accept settlement and compensation writes.
- `POST /api/v1/groups/{groupId}/restore` — owner; `{"expectedRevision":n}`; not archived → `409 GROUP_NOT_ARCHIVED`. Revoked invitations and links stay revoked.

`Group`: `{"id":1,"name":"Goa trip","description":null,"type":"SHARED_EXPENSES","currency":"INR","status":"ACTIVE"|"ARCHIVED","revision":0,"myMembership":Membership,"createdAt":"…","updatedAt":"…","archivedAt":null}`.

### Members and roles
- `GET /api/v1/groups/{groupId}/members?status=ACTIVE|LEFT|REMOVED&search=&page=&size=` — active callers only (former members → `403`). Omitting `status` includes all membership statuses; optional `search` matches username or display name case-insensitively (maximum 100 characters).
- `POST /api/v1/groups/{groupId}/members/{membershipId}/role` — owner only; `{"expectedGroupRevision":n,"expectedMemberRevision":n,"role":"ADMIN"|"MEMBER"}`. The owner cannot change their own role (use transfer).
- `POST /api/v1/groups/{groupId}/transfer-owner` — owner only; `{"expectedGroupRevision":n,"expectedMemberRevision":n,"newOwnerMembershipId":id}` (revision of the new owner). The previous owner becomes an active `ADMIN`. Every group has exactly one owner (the database rejects a second).
- `POST /api/v1/groups/{groupId}/members/{membershipId}/remove` — `{"expectedGroupRevision":n,"expectedMemberRevision":n}`. The owner may remove any other member; an admin may remove ordinary members only (never the owner or another admin). The row becomes `REMOVED`, role `MEMBER`, and any pending invitation for that user is revoked. Removing yourself → `403` (owner: `409 OWNER_TRANSFER_REQUIRED`).
- `POST /api/v1/groups/{groupId}/leave` — `{"expectedGroupRevision":n,"expectedMemberRevision":n}` (your own membership revision). Owner → `409 OWNER_TRANSFER_REQUIRED`. Already inactive → `409 MEMBER_INACTIVE`.

Role, transfer, remove and leave return `{"group":Group,"membership":Membership}` (for transfer, the new owner's membership).

`Membership`: `{"id":10,"username":"alice","displayName":"Alice"|null,"role":"OWNER"|"ADMIN"|"MEMBER","status":"ACTIVE"|"LEFT"|"REMOVED","exitReason":null|"VOLUNTARY"|"ADMIN_DEACTIVATED","revision":0,"firstJoinedAt":"…","joinedAt":"…","leftAt":null}`. No user ID, mobile number or account data. A membership row is stable: leaving and rejoining reuse the same `id` and `firstJoinedAt`, so later unsettled balances stay attached to it.

### Activity
- `GET /api/v1/groups/{groupId}/activity?page=&size=` — newest first. Owner/admins see every event; active members see all except invitation and link events; former members see only events whose subject is their own membership.

### Group workspace financial activity
- `GET /api/v1/groups/{groupId}/financial-activity?size=20&beforeTime=&beforeSource=&beforeId=` — authenticated current or former group member. `size` is 1–100. The first request omits all cursor fields; subsequent requests supply all three fields from the preceding response's `next` object. `data` is `{"items":[{"id":1,"source":1,"resourceId":1,"kind":"CREATED","expenseKind":"SHARED","status":"POSTED","description":"Dinner","username":"alice","displayName":null,"amount":100.00,"myShare":40.00,"createdAt":"…"}],"next":{"time":"…","source":1,"id":1}|null}`. Source 1 is an immutable expense revision (`CREATED`, `CORRECTED`, or `REVERSED`); source 2 is a settlement transition (`kind` is `SETTLEMENT`, `expenseKind` is null, and `status` is the transition's state). `id` is unique within its source and `resourceId` identifies the expense or settlement. `amount`, `myShare`, actor fields, and settlement description may be null. Sort is descending timestamp, source, then ID. Former members see only expenses they authored or participated in at any revision, with the amount redacted for non-authors and only their own share; settlement visibility matches the settlement list. No private account selections are returned.
- `GET /api/v1/groups/{groupId}/balances/mine` — current or former member; returns `{"netOutstanding":0.00}` for their own group balance. Positive means owed to the caller, negative means owed by the caller. It does not expose personal accounts.
- `GET /api/v1/groups/{groupId}/payment-decisions?page=&size=` — current or former member; a page of pending payment and compensation requests the caller may respond to, ordered by creation time descending, then kind and ID. `items` contain `{"id":1,"kind":"SETTLEMENT"|"COMPENSATION","settlementId":1,"positionId":2,"amount":200.00,"createdAt":"…"}`. The settlement detail contains the current revisions and actions; this read does not confirm anything. Business decisions are limited to the employee or a different active owner/admin acting for the business.

`Activity`: `{"id":1,"type":"MEMBER_JOINED","actor":{"username":"…","displayName":…},"subjectMembershipId":10|null,"subject":{…}|null,"invitationId":null,"inviteLinkId":null,"categoryId":null,"previousRole":null,"newRole":"MEMBER","previousStatus":null,"newStatus":"ACTIVE","groupRevision":3,"createdAt":"…"}`. Types: `GROUP_CREATED`, `GROUP_UPDATED`, `GROUP_ARCHIVED`, `GROUP_RESTORED`, `MEMBER_JOINED`, `MEMBER_REJOINED`, `MEMBER_LEFT`, `MEMBER_REMOVED`, `ROLE_CHANGED`, `OWNERSHIP_TRANSFERRED`, `INVITATION_CREATED`, `INVITATION_ACCEPTED`, `INVITATION_DECLINED`, `INVITATION_REVOKED`, `INVITATION_EXPIRED`, `LINK_CREATED`, `LINK_REVOKED`, `CATEGORY_CREATED`, `CATEGORY_UPDATED`. The audit table is append-only.

### Group categories
- `GET /api/v1/groups/{groupId}/categories?status=ACTIVE|INACTIVE&search=&page=&size=` — active callers; omitting `status` includes both statuses. Optional `search` matches the category name case-insensitively (maximum 100 characters).
- `POST /api/v1/groups/{groupId}/categories` — owner/admin; `{"expectedGroupRevision":n,"name":"Food"}`; `201` `{"category":Category,"groupRevision":n}`. Names are unique per group after trimming, Unicode normalization and lowercasing → `409 GROUP_CATEGORY_NAME_TAKEN`.
- `PATCH /api/v1/groups/{groupId}/categories/{categoryId}` — owner/admin; `{"expectedGroupRevision":n,"expectedRevision":n,"name"?:"…","status"?:"ACTIVE"|"INACTIVE"}`.

`Category`: `{"id":1,"groupId":1,"name":"Food","status":"ACTIVE","revision":0,"createdAt":"…","updatedAt":"…"}`.

### Targeted invitations
- `GET /api/v1/groups/{groupId}/invitations?page=&size=` — owner/admin.
- `POST /api/v1/groups/{groupId}/invitations` — owner/admin; requires `Idempotency-Key`; `{"expectedGroupRevision":n,"target":{"kind":"GROUP_USER_REF"|"USERNAME"|"USER_CODE","value":"…"}}`; `201` `{"invitation":Invitation,"groupRevision":n}`. Target resolution is exact (usernames case-insensitive) and counts toward the lookup rate limit (`429 GROUP_IDENTITY_RATE_LIMITED`); every miss → `404 GROUP_USER_NOT_FOUND`. Already an active member → `409 MEMBER_ALREADY_ACTIVE`; a still-valid pending invitation → `409 INVITATION_ALREADY_PENDING` (an expired one is closed as `EXPIRED` and replaced). Invitations expire after seven days. A removed member can only return through a new targeted invitation.
- `POST /api/v1/groups/{groupId}/invitations/{invitationId}/revoke` — owner/admin; `{"expectedGroupRevision":n,"expectedRevision":n}`. Already revoked → `200` unchanged; accepted/declined → `409 INVITATION_ALREADY_USED`; expired → `410 INVITATION_EXPIRED`.
- `GET /api/v1/group-invitations?page=&size=` — the caller's own received invitations (any status), newest first. Shows only the group name/type and inviter; no members or history.
- `POST /api/v1/group-invitations/{invitationId}/accept` — target only (anyone else → `404`); `{"expectedRevision":n}`; `200` `{"group":Group,"joined":true}`. Reactivates the caller's previous membership row (`LEFT` or `REMOVED`) as `MEMBER`, or creates one. Retrying an accepted invitation while active → `200` with `joined:false`. Declined → `409 INVITATION_ALREADY_USED`; revoked → `410 INVITATION_REVOKED`; expired → `410 INVITATION_EXPIRED`; archived group → `409 GROUP_ARCHIVED`.
- `POST /api/v1/group-invitations/{invitationId}/decline` — target only; `{"expectedRevision":n}`; returns `Invitation`. Repeating a decline returns it unchanged.

`Invitation`: `{"id":1,"groupId":1,"groupName":"Goa trip","groupType":"SHARED_EXPENSES","inviter":{"username":"…","displayName":…},"target":{"username":"…","displayName":…},"status":"PENDING"|"ACCEPTED"|"DECLINED"|"REVOKED"|"EXPIRED","revision":0,"createdAt":"…","expiresAt":"…","respondedAt":null}`. `EXPIRED` is reported as soon as `expiresAt` passes, even before the row is closed.

### Invite links
- `GET /api/v1/groups/{groupId}/invite-links?page=&size=` — owner/admin. Never includes codes.
- `POST /api/v1/groups/{groupId}/invite-links` — owner/admin; `{"expectedGroupRevision":n,"clientRequestId":"<UUID>"}`; `201` `{"link":InviteLink,"code":"G-…43 chars","groupRevision":n}`. The code (256 random bits, base64url) is returned **only in this response**; the server stores only its SHA-256 hash and never logs or replays it. Repeating a `clientRequestId` (case-insensitive) → `409 INVITE_LINK_SECRET_UNAVAILABLE`, even if the first response was lost: revoke that link and create another. Links expire after seven days.
- `POST /api/v1/groups/{groupId}/invite-links/{linkId}/revoke` — owner/admin; `{"expectedGroupRevision":n,"expectedRevision":n}`. Already revoked → `200` unchanged.
- `POST /api/v1/groups/{groupId}/invite-links/{linkId}/rotate` — owner/admin; `{"expectedGroupRevision":n,"expectedRevision":n,"clientRequestId":"<UUID>"}`; revokes the link and returns a new one exactly like create (`201`).
- `POST /api/v1/group-invite-links/preview` — activated caller; `{"code":"G-…"}`; `{"groupName":"…","groupType":"…","expiresAt":"…","myMembershipStatus":null|"ACTIVE"|"LEFT"|"REMOVED"}`. Joins nothing.
- `POST /api/v1/group-invite-links/accept` — activated caller; `{"code":"G-…"}`; `200` `{"group":Group,"joined":true|false}`. Accepting is explicit membership consent. An active member gets `joined:false`; a member who left is reactivated with the same membership; a removed member → `409 READMISSION_INVITE_REQUIRED`; archived group → `409 GROUP_ARCHIVED`.
- Preview and accept count toward `GROUP_INVITE_LINK_MAX_REQUESTS` (default 10) per `GROUP_INVITE_LINK_WINDOW` (default 1m) per user (`429 GROUP_IDENTITY_RATE_LIMITED`). Malformed and unknown codes both → `404 GROUP_INVITATION_NOT_FOUND`; revoked → `410 INVITATION_REVOKED`; expired → `410 INVITATION_EXPIRED`. Codes are sent in the body, never the URL, so they do not reach access logs.

`InviteLink`: `{"id":1,"groupId":1,"creatorMembershipId":10,"clientRequestId":"…","status":"ACTIVE"|"REVOKED"|"EXPIRED","revision":0,"createdAt":"…","expiresAt":"…","revokedAt":null}`.

### Permissions summary
| Action | Owner | Admin | Member | Former member | Outsider |
| --- | --- | --- | --- | --- | --- |
| View group summary / own membership | ✓ | ✓ | ✓ | ✓ | 404 |
| Members, categories, activity (role-scoped) | ✓ | ✓ | ✓ | own activity only | 404 |
| Edit group, categories, invitations, links | ✓ | ✓ | 403 | 403 | 404 |
| Change roles, transfer ownership, archive, restore | ✓ | 403 | 403 | 403 | 404 |
| Remove member | anyone but self | ordinary members | 403 | 403 | 404 |
| Leave | transfer first | ✓ | ✓ | 409 | 404 |

## Group shared expenses
Shared expenses in `SHARED_EXPENSES` groups (Chunk 10). The signed-in author is always the single payer. Posting
records exact allocations and directed participant → payer obligations inside the group; it never writes a personal
account, transaction, category or report. Corrections and reversals by the author are documented in
[Group expense corrections and reversals](#group-expense-corrections-and-reversals); settlements in
[Group settlements](#group-settlements). Personal account linking is **not implemented yet**. Business groups use the same endpoints with a different body; see
[Group business expenses](#group-business-expenses).

- Gate: posting and preview require `FEATURE_GROUP_SHARED_EXPENSES=true` plus the membership and identity flags;
  otherwise `409 FEATURE_DISABLED`. Reads stay available. Capability `groupSharedExpenses` reports the combined gate.
  Enable it in production only together with `FEATURE_GROUP_SETTLEMENTS`, otherwise members accrue balances they
  cannot settle in-app.
- Bodies are strict (`400 VALIDATION_ERROR` with `errors`). Money and percentages must be JSON numbers (never
  strings) and are read exactly; a string amount → `400 VALIDATION_ERROR`. Malformed JSON → `400 BAD_REQUEST`.
- Visibility follows membership: active members see every expense of the group (including ones before they joined);
  former members see only expenses they authored (full view) or took part in (`PERSONAL_SLICE`); outsiders get
  `404 GROUP_NOT_FOUND`; an expense ID from another group, or one a former member had no part in →
  `404 GROUP_EXPENSE_NOT_FOUND`.

### Owner-private draft and compensation previews
- `GET /api/v1/users/me/group-projections` returns one owner-private row per source kind and ID, including
  its complete reconciliation-item revision history. State is resolved before optional `state` filtering,
  counting and pagination; rows are ordered by the latest revision item's ID descending. `COMPENSATION`
  rows remain distinct from their parent receipt. The opt-in `includeSourceLabels=true` adds `groupName`
  and, when its source exists, `sourceLabel`; without it the original response shape remains unchanged.
  Labels contain only group-visible information for the owner's entitled sources. Former members retain
  their own entitled source rows.
- `GET /api/v1/users/me/group-projections/expenses/{expenseId}` returns that owner's expense reconciliation row
  in the same shape, or `null` when the caller has no row. It never returns another member's private transactions.
- `GET /api/v1/users/me/group-projections/settlements/{receiptId}/source` returns
  `{"groupId":3,"settlementId":4}` for the authenticated receipt party's reconciliation item, including
  former members. An unrelated or unknown receipt returns `404 GROUP_SETTLEMENT_NOT_FOUND`. This direct
  lookup avoids scanning group settlement pages and exposes no private ledger details.
  Deploy the backend before a frontend using this lookup; older frontends and pending writes remain compatible.
- `POST /api/v1/users/me/group-projections/draft-expenses/{groupId}/preview` accepts the create body including
  `myPersonalPosting`. It validates the current group, allocations and caller-owned private selections without
  writing or reserving anything. It returns
  `{"groupRevision":3,"expenseAmount":400.00,"moneyChange":-1000.00,"privateEffects":[{"accountId":9,"change":600.00}],"notices":["…"]}`.
  The ordinary group expense preview does not validate or return the private posting. Both previews are non-binding.
- `myPersonalPosting` has `moneyAccountId`, optional `expenseCategoryId`, and `partyMappings` (up to 50):
  `[{"partyKind":"MEMBER","membershipId":11,"personAccountId":9}]`, or
  `[{"partyKind":"BUSINESS","personAccountId":9}]` for a business. Shared positive own shares require an owned active
  expense category; a business claim has zero personal expense and rejects a category. Existing business
  receivable-only requests without `moneyAccountId` remain supported by creation; the new draft preview describes
  account-linked requests. No name-based mapping occurs.
- `POST /api/v1/users/me/group-projections/settlement-compensations/{compensationId}/preview` accepts the same
  body as compensation acceptance: `{"expectedSourceRevision":1,"expectedProjectionRevision":0,
  "expectedReceiptRevision":1,"moneyAccountId":8,"partyMappings":[{"partyKind":"MEMBER","membershipId":11,
  "personAccountId":9}]}`. It returns `ProjectionPreview` with `sourceKind:"COMPENSATION"`, the compensation ID and
  revision, `mode:"COMPENSATION"`, `expenseAmount`, `moneyChange`, `privateEffects`, and `notices`.
  The caller must be a receipt party and have already imported that receipt; stale revisions and compensations
  already incorporated into a late receipt import are rejected. The existing idempotent `/accept` endpoint uses the
  same checks and never reapplies an incorporated compensation.
- These endpoints and their effects are visible only to the authenticated owner. Group expense, activity and
  settlement responses do not disclose the selected private accounts or categories.

### Create and preview
- `POST /api/v1/groups/{groupId}/expenses` — active member; requires `Idempotency-Key`; `201` `GroupWriteAck`.
- `POST /api/v1/groups/{groupId}/expenses/preview` — same body, no key; `200` `ExpensePreview`. Writes, reserves and
  authorizes nothing; create revalidates everything.

Body:
```json
{"expectedGroupRevision":3,"amount":100.00,"transactionDate":"2026-01-10","description":"Dinner",
 "groupCategoryId":7,
 "split":{"method":"EQUAL","participants":[{"membershipId":10},{"membershipId":11},{"membershipId":12}]}}
```
- `amount` 0.01 to 99999999999999999.99 with at most two decimals, otherwise `400 INVALID_AMOUNT`.
- `transactionDate` `YYYY-MM-DD`; `description` 1–500 characters after trimming; `groupCategoryId` optional.
- `split.method`: `EQUAL` (items `{"membershipId"}`), `EXACT` (items `{"membershipId","amount"}`, each ≥ 0 with two
  decimals, summing exactly to `amount`) or `PERCENT` (items `{"membershipId","percentage"}`, each 0–100 with at most
  four decimals, summing exactly to 100.0000). Other item fields → `400 VALIDATION_ERROR`.
- 1–200 distinct participants, all active members of this group. The payer may be left out. Zero shares are stored
  but create no obligation; at least one share must be positive. Duplicates, an EXACT total mismatch or no positive
  share → `400 INVALID_SPLIT`; bad percentages → `400 INVALID_PERCENTAGE`.
- Rounding (EQUAL/PERCENT): every share is first rounded down to the paisa; the leftover paise go one each to the
  largest fractional remainders, ties by lowest membership ID. 100.00 / 3 → 33.34, 33.33, 33.33. 0.05 at
  33.3333 / 33.3333 / 33.3334 % → 0.02, 0.01, 0.02.
- `payerMembershipId` → `400 VALIDATION_ERROR` (another member cannot be the payer). Optional `myPersonalPosting`
  links only the author's private books when `groupPersonalProjection` is enabled; otherwise it returns
  `409 FEATURE_DISABLED`. A requested private posting and the group expense commit atomically.
- Errors: participant not in this group or guessed → `404 GROUP_MEMBER_NOT_FOUND`; participant left/removed →
  `409 MEMBER_INACTIVE`; category of another group → `404 GROUP_CATEGORY_NOT_FOUND`; inactive category →
  `409 CATEGORY_INACTIVE`; caller is a former member → `403 GROUP_PERMISSION_DENIED`; archived group →
  `409 GROUP_ARCHIVED`; `BUSINESS_EXPENSES` group with a `split` → `400 VALIDATION_ERROR` (`errors.split`); missing
  `split` → `400 VALIDATION_ERROR` (`errors.split`); `claimantMembershipId` on a shared group → `400 VALIDATION_ERROR`;
  stale `expectedGroupRevision` →
  `409 REVISION_CONFLICT`; unresolved lock contention → `409 GROUP_WRITE_CONFLICT`.
- Idempotency: the same key and an equivalent body (participant order and number formatting do not matter) replays
  the stored `201`, even after the group revision moved; a different body → `409 IDEMPOTENCY_PAYLOAD_MISMATCH`;
  missing/invalid key → `400 BAD_REQUEST`. Posting does not change the group `revision`.

`GroupWriteAck`: `{"operationId":55,"resourceType":"GROUP_EXPENSE","resourceId":21,"revision":0,"receiptId":null}`
(`operationId` is the immutable revision record). Fetch the expense for details under current permissions.

`ExpensePreview`: `{"groupId":1,"groupRevision":3,"currency":"INR","amount":100.00,"transactionDate":"2026-01-10","description":"Dinner","groupCategory":{"id":7,"name":"Food"}|null,"splitMethod":"EQUAL","payer":MemberRef,"payerShare":33.34,"allocations":[{"membershipId":10,"member":{"username":"…","displayName":…},"amount":33.34,"percentage":null,"baseAmount":33.33,"remainderAwarded":true},…],"rounding":{"unit":"0.01","rule":"LARGEST_REMAINDER_LOWEST_MEMBERSHIP_ID","remainderPaise":1,"explanation":"…"},"obligations":[{"debtor":MemberRef,"creditor":MemberRef,"amount":33.33},…],"expenseKind":"SHARED","businessClaim":null}`.
`MemberRef`: `{"membershipId":11,"username":"bob","displayName":null}`.

### Reading expenses
- `GET /api/v1/groups/{groupId}/expenses?fromDate=&toDate=&groupCategoryId=&authorMembershipId=&participantMembershipId=&status=POSTED|REVERSED&page=&size=`
  — newest `transactionDate` first, then highest ID. `fromDate` after `toDate` → `400 INVALID_DATE_RANGE`; other
  status values → `400 BAD_REQUEST`. Items are `GroupExpenseSummary`:
  `{"id":21,"groupId":1,"revision":0,"status":"POSTED","visibility":"FULL"|"PERSONAL_SLICE","authorMembershipId":10,"author":MemberRef,"amount":100.00|null,"transactionDate":"2026-01-10","description":"Dinner","groupCategory":{…}|null,"splitMethod":"EQUAL"|null,"participantCount":3|null,"myShare":33.33|null,"createdAt":"…","updatedAt":"…","expenseKind":"SHARED"|"BUSINESS","businessClaim":BusinessClaim|null}`.
  `myShare` is the caller's allocation (null if not a participant). In a personal slice `amount`, `splitMethod` and
  `participantCount` are null. `expenseKind` and `businessClaim` were appended in Chunk 11; shared expenses always
  have `expenseKind:"SHARED"` and `businessClaim:null`.
- `GET /api/v1/groups/{groupId}/expenses/{expenseId}` — `GroupExpense`: the summary fields (without
  `participantCount`/`myShare`) plus `"allocations":[{"membershipId":10,"member":{…},"amount":33.34,"percentage":null},…]`
  ordered by membership ID. A personal slice lists only the caller's allocation, with `percentage` null.

### Positions and balances
- `GET /api/v1/groups/{groupId}/positions?membershipId=&outstandingOnly=false&page=&size=` — one position per member
  pair that ever had an obligation, ordered by the lower then higher membership ID. Reciprocal obligations net within
  the pair only, never across pairs or groups. `PositionResponse`:
  `{"positionId":3,"kind":"SHARED_PAIR","revision":2,"parties":[PositionParty,PositionParty],"debtor":PositionParty|null,"creditor":PositionParty|null,"amount":16.67}`
  with `PositionParty` `{"kind":"MEMBER","membershipId":10,"username":"…","displayName":…,"groupId":null,"businessEntityId":null,"name":null}`
  (the last three fields were appended in Chunk 11 and are only set on a `BUSINESS` party); a pair netted to zero has
  null debtor/creditor and amount `0.00`. Former members see only their own pairs (another `membershipId` → `403`);
  a membership of another group → `404 GROUP_MEMBER_NOT_FOUND`.
- `GET /api/v1/groups/{groupId}/positions/{positionId}` — one `PositionResponse` as above, including settled positions. Active members can read group positions; former members can read only their own, otherwise `404 GROUP_POSITION_NOT_FOUND`.
- `GET /api/v1/groups/{groupId}/positions/{positionId}/activity?page=&size=` — the same position visibility rules. A page of immutable contributing events ordered by descending event ID: `{"id":1,"type":"EXPENSE_SHARE"|"BUSINESS_CLAIM"|"SHARE_ADJUSTMENT"|"CLAIM_ADJUSTMENT"|"SETTLEMENT"|"COMPENSATION","expenseId":1|null,"expenseRevision":0|null,"settlementId":1|null,"debtorMembershipId":10|null,"creditorMembershipId":11|null,"amount":450.00,"createdAt":"…"}`. A null party ID denotes the business; an expense or settlement ID links to the authorized source. These are directed ledger events, not a second balance or a record of pending proposals.
- `GET /api/v1/groups/{groupId}/balances?page=&size=` —
  `{"groupId":1,"currency":"INR","visibility":"FULL","totalExpense":160.00,"expenseCount":2,"members":Page<MemberBalance>,"groupType":"SHARED_EXPENSES","business":null}`
  with `MemberBalance` `{"membershipId":10,"member":{…},"status":"ACTIVE"|"LEFT"|"REMOVED","lifetimePaid":100.00,"lifetimeShare":83.34,"netOutstanding":16.66}`.
  Members are ordered by membership ID and include former members. `lifetimePaid`/`lifetimeShare` cover posted
  expenses; `netOutstanding` is positive when the group owes the member, and all members' values sum to zero. A
  former member gets `visibility:"PERSONAL_SLICE"`, only their own row, and null totals. `groupType` and `business`
  were appended in Chunk 11 (`business` is only set for an active member of a business group).

## Group business expenses
Business claims in `BUSINESS_EXPENSES` groups (Chunk 11). A member posts an expense **they paid**; it is recorded
immediately with no approval. Business spend increases by the full amount and the group's stable **business entity**
owes that member (the claimant) the full amount. Colleagues receive no share, and no member, owner, personal `PERSON`
or `MONEY` account stands in for the business. Nothing is written to any personal ledger; private employee-account
linking is a later chunk. Reimbursement is a counterpart-confirmed settlement ([Group settlements](#group-settlements));
author corrections and reversals are in
[Group expense corrections and reversals](#group-expense-corrections-and-reversals).

- Gate: posting and preview in a business group require `FEATURE_GROUP_BUSINESS_EXPENSES=true` plus the membership
  and identity flags; otherwise `409 FEATURE_DISABLED` (`FEATURE_GROUP_SHARED_EXPENSES` is independent). Reads stay
  available. Capability `groupBusinessExpenses` reports the combined gate. Enable it in production only together with
  `FEATURE_GROUP_SETTLEMENTS`, otherwise employees accrue claims the business cannot reimburse in-app.
- Same endpoints as shared expenses: `POST /api/v1/groups/{groupId}/expenses` (requires `Idempotency-Key`, `201`
  `GroupWriteAck`) and `POST /api/v1/groups/{groupId}/expenses/preview` (no key, `200` `ExpensePreview`, writes and
  reserves nothing). The group type decides which shape is valid.

Body (no `split`):
```json
{"expectedGroupRevision":3,"amount":1000.00,"transactionDate":"2026-01-10","description":"Client taxi",
 "groupCategoryId":7,"claimantMembershipId":11}
```
- `amount`, `transactionDate`, `description`, `groupCategoryId` and `expectedGroupRevision` follow the shared rules.
- `claimantMembershipId` is optional and must be the caller's own membership: the claimant is always the signed-in
  author. Any other membership → `403 GROUP_PERMISSION_DENIED`.
- Shape boundaries: `split` on a business group → `400 VALIDATION_ERROR` (`errors.split`); `split` together with
  `claimantMembershipId` → `400 VALIDATION_ERROR` (`errors.claimantMembershipId`); unknown fields (for example
  `businessEntityId`) → `400 VALIDATION_ERROR`; `payerMembershipId` → `400`; `myPersonalPosting` requires the private
  projection capability.
- Owners and admins may claim too. Other errors as for shared expenses (former member → `403`, archived group →
  `409 GROUP_ARCHIVED`, stale revision → `409 REVISION_CONFLICT`, outsider → `404 GROUP_NOT_FOUND`).
- Idempotency: fingerprint schema `group.business-expense.create.v1`; same key and equivalent body replays the stored
  `201`; a different body (including adding `claimantMembershipId`) → `409 IDEMPOTENCY_PAYLOAD_MISMATCH`. Posting does
  not change the group `revision`.

Business preview: `{…same head…,"splitMethod":null,"payer":MemberRef,"payerShare":null,"allocations":[],"rounding":null,"obligations":[],"expenseKind":"BUSINESS","businessClaim":BusinessClaim}`.

`BusinessClaim`: `{"business":PositionParty,"claimantMembershipId":11,"claimant":MemberRef,"amount":1000.00}` where the
business party is `{"kind":"BUSINESS","membershipId":null,"username":null,"displayName":null,"groupId":1,"businessEntityId":4,"name":"Office"}`
(`name` is the current group name).

Reads:
- Expenses: `expenseKind:"BUSINESS"`, `splitMethod:null`, `allocations:[]`, `participantCount:null`, `myShare:null`
  and `businessClaim` set. Active members see every business expense; a former member sees only claims they authored.
- Positions: one `BUSINESS_CLAIM` position per (business entity, employee), `parties:[business, employee]`; the
  debtor is the business while it owes the employee. A former member sees only their own claim.
- Balances: `lifetimeShare` is `null` for every member (business costs are not split); `netOutstanding` is what the
  business owes the member. For active members `business` is
  `{"business":PositionParty,"netOutstanding":-1000.00,"totalLiability":1000.00,"totalReceivable":0.00,"offsetsMemberBalances":true}`:
  member nets are offset by the business entity, so **business `netOutstanding` plus all member values is zero**.
  `totalLiability` is the total the business owes employees. A former member sees only their own row and
  `business:null`.

Example: an employee pays 1,000 → business `totalExpense` 1,000, `totalLiability` 1,000, employee `netOutstanding`
+1,000, every colleague 0.00, and no personal expense/income for anyone.

Archive gate: archiving a business group requires, for every employee with a nonzero claim balance or a confirmed
business settlement receipt that is not fully compensated, an active owner or admin **other than that employee** to
act for the business later; otherwise `409 BUSINESS_REPRESENTATIVE_REQUIRED` (appoint another admin first). Because a
reimbursed employee's receipt usually stays uncompensated, a group whose sole owner was reimbursed as an employee needs
another admin before it can be archived. An archived business group keeps every claim readable and settleable.

## Group expense corrections and reversals
Chunk 13. Only the expense's **author, while an active member**, may correct or reverse it. Owners, admins and other
members cannot (`403 GROUP_PERMISSION_DENIED`); neither can a former author (`403`). Each change appends an immutable
revision (`CORRECTED` or `REVERSED`, with actor, reason and timestamp), the new version's allocations, and, per affected
pair or claim, one adjustment event for the **difference** between the new and current obligation. Earlier revisions,
allocations and events are never updated or deleted, and no balance is clamped: if a pair was already brought to zero,
a lower corrected amount creates a legitimate obligation in the reverse direction (600 → 400 after offsetting 600 →
the payer now owes the participant 200). A reversal is a visible `REVERSED` revision, not a deletion. Nothing touches a
personal ledger, and the group `revision` does not change.

- Gate: the same kind gate as posting (`FEATURE_GROUP_SHARED_EXPENSES` or `FEATURE_GROUP_BUSINESS_EXPENSES`, plus the
  membership and identity flags); otherwise `409 FEATURE_DISABLED`. Reads stay available.
- `POST /api/v1/groups/{groupId}/expenses/{expenseId}/corrections` — requires `Idempotency-Key`; `200` `GroupWriteAck`
  with the new expense `revision` (`operationId` is the new revision record).
- `POST /api/v1/groups/{groupId}/expenses/{expenseId}/corrections/preview` — same body, no key, `reason` optional; `200`
  `ExpenseChangePreview`. Author only; writes, locks and reserves nothing.
- `POST /api/v1/groups/{groupId}/expenses/{expenseId}/reverse` — requires `Idempotency-Key`; `200` `GroupWriteAck`.
- `POST /api/v1/groups/{groupId}/expenses/{expenseId}/reverse/preview` — no key, `reason` optional; `200`
  `ExpenseChangePreview` with `after:null`.
- `GET /api/v1/groups/{groupId}/expenses/{expenseId}/revisions?page=&size=` — newest first; same visibility as the
  expense itself.

Correction body (the replacement is a complete new version, validated like a creation body without
`expectedGroupRevision`; business replacements have no `split`):
```json
{"expectedGroupRevision":3,"expectedRevision":0,"reason":"Wrong amount on the bill",
 "replacement":{"amount":1200.00,"transactionDate":"2026-01-10","description":"Dinner","groupCategoryId":7,
   "split":{"method":"EXACT","participants":[{"membershipId":10,"amount":500.00},{"membershipId":11,"amount":100.00},
     {"membershipId":12,"amount":600.00}]}}}
```
Reversal body: `{"expectedGroupRevision":3,"expectedRevision":1,"reason":"Posted twice"}`.

- `expectedRevision` is the expense `revision` the author saw; a mismatch (another tab already changed it) →
  `409 REVISION_CONFLICT`, as is a stale `expectedGroupRevision`. Reload and decide again.
- `reason`: required on writes, trimmed, 1–500 characters (`400 VALIDATION_ERROR`, `errors.reason`).
- Replacement field errors are keyed under `replacement.` (for example `errors["replacement.amount"]`,
  `errors["replacement.split.participants"]`); error codes match creation (`INVALID_AMOUNT`, `INVALID_SPLIT`,
  `INVALID_PERCENTAGE`, `VALIDATION_ERROR`). `replacement.payerMembershipId` / `replacement.claimantMembershipId` →
  `400` (payer and claimant are always the author and cannot change). A `split` on a business expense or a missing
  `split` on a shared one → `400` (`errors["replacement.split"]`). `myPersonalPosting` → `409 FEATURE_DISABLED`.
- A replacement identical to the current version → `400 VALIDATION_ERROR` (`errors.replacement`).
- Participants: active members, or members already in the **current** version even if they have since left or been
  removed (their historical share may be adjusted or dropped). Adding a former member who was not part of it →
  `409 MEMBER_INACTIVE`; unknown or another group's membership → `404 GROUP_MEMBER_NOT_FOUND`.
- Category: the current category may be kept even if since deactivated; a different one must be an active category of
  this group (`404 GROUP_CATEGORY_NOT_FOUND` / `409 CATEGORY_INACTIVE`).
- Already reversed → `409 GROUP_EXPENSE_REVERSED` (for both correction and reversal). Archived group →
  `409 GROUP_ARCHIVED`. Unresolved lock contention → `409 GROUP_WRITE_CONFLICT`.
- Idempotency: fingerprint schemas `group.expense.correct.v1`, `group.business-expense.correct.v1` and
  `group.expense.reverse.v1` (each includes the group, expense, both expected revisions, the trimmed reason and the
  canonical replacement). Same key and equivalent body replays the stored `200`; a different body, or reusing the key
  for another operation → `409 IDEMPOTENCY_PAYLOAD_MISMATCH`; missing/invalid key → `400 BAD_REQUEST`.

Adjustment events: shared expenses append `SHARE_ADJUSTMENT` (participant → payer when the share grew, payer →
participant when it shrank or was removed); business expenses append `CLAIM_ADJUSTMENT` (business → claimant when the
claim grew, claimant → business when it shrank). A reversal appends the adjustments that bring this expense's
obligations to zero and copies the reversed version's allocations into the `REVERSED` revision. Read models use the
current revision only: `GET …/expenses/{id}` shows the latest version (with `status:"REVERSED"` after a reversal),
`lifetimePaid`/`lifetimeShare`/`totalExpense`/`expenseCount` count each posted expense once at its current revision
and exclude reversed ones, and `netOutstanding`/positions sum every event exactly once (sums stay zero).

`ExpenseChangePreview`:
`{"groupId":1,"groupRevision":3,"currency":"INR","expenseId":21,"expectedRevision":0,"changeKind":"CORRECTED"|"REVERSED","expenseKind":"SHARED"|"BUSINESS","before":ExpenseVersion,"after":ExpenseVersion|null,"rounding":Rounding|null,"adjustments":[ObligationChange,…],"positions":[PositionEffect,…]}`
- `ExpenseVersion`: `{"revision":0,"status":"POSTED","amount":900.00|null,"transactionDate":"…","description":"…","groupCategory":{…}|null,"splitMethod":"EQUAL"|null,"allocations":[{"membershipId":10,"member":{…},"amount":300.00,"percentage":null},…],"businessClaim":BusinessClaim|null}`.
- `ObligationChange`: `{"eventId":91|null,"eventType":"EXPENSE_SHARE"|"BUSINESS_CLAIM"|"SHARE_ADJUSTMENT"|"CLAIM_ADJUSTMENT","positionId":3|null,"debtor":PositionParty,"creditor":PositionParty,"amount":200.00}`
  — the debtor owes the creditor `amount` more (`eventId`/`positionId` are null in a preview for events/positions
  that do not exist yet).
- `PositionEffect`: `{"positionId":3|null,"kind":"SHARED_PAIR"|"BUSINESS_CLAIM","parties":[…],"before":Balance,"after":Balance}`
  with `Balance` `{"debtor":PositionParty|null,"creditor":PositionParty|null,"amount":300.00}` — the pair's whole
  current outstanding (all expenses) before and after this change.

`ExpenseRevisionResponse` (items of the revisions page):
`{"id":55,"revision":1,"changeKind":"CREATED"|"CORRECTED"|"REVERSED","status":"POSTED"|"REVERSED","visibility":"FULL"|"PERSONAL_SLICE","actorMembershipId":11,"actor":MemberRef,"reason":"…"|null,"createdAt":"…","version":ExpenseVersion,"obligationChanges":[ObligationChange,…]}`.
A former participant gets `PERSONAL_SLICE`: each version's `amount`/`splitMethod` are null, `allocations` holds only
their own row (empty in a version that dropped them) and `obligationChanges` only events they are party to, so a
participant removed by a correction still sees the obligation it cancelled. Someone with no part in the expense →
`404 GROUP_EXPENSE_NOT_FOUND`.

Settlement hook: every posting, correction and reversal notifies `GroupPositionChangeListener` beans inside the write
transaction with the affected position IDs (ascending). The registered production listener,
`SettlementProposalInvalidationListener`, checks that the positions belong to the group and passes their advanced
revisions to every `PendingSettlementProposalInvalidator`. Since Chunk 14 the settlement module implements that port:
every `PENDING` settlement proposal on an affected position whose `positionRevision` is older becomes `INVALIDATED`
(`invalidationCause:"EXPENSE_CHANGED"`); confirmed receipts and compensation proposals are not touched (see
[Group settlements](#group-settlements)). If the hook fails, the whole
write rolls back and the request returns `500`; nothing is stored under its `Idempotency-Key`, so an unchanged retry
can post. The hook adds no API fields.

## Group settlements
Chunk 14. A settlement **records a payment made outside the app** (cash, UPI, bank transfer); it never moves real
money or a personal account. One party proposes, the **counterpart** confirms; a proposal alone changes no balance.
Confirmation locks and revalidates the position, then appends exactly one `SETTLEMENT` financial event plus an immutable
receipt. Confirmed settlements are never edited or deleted; a mistaken one is offset by a counterpart-confirmed
**compensation**.

- Gate: every write requires `FEATURE_GROUP_SETTLEMENTS=true` plus `FEATURE_GROUP_MEMBERSHIP` and
  `FEATURE_GROUP_IDENTITY`; otherwise `409 FEATURE_DISABLED` and nothing is stored. Reads stay available. Capability
  `groupSettlements` reports the combined gate. Settlement does **not** depend on the expense posting flags, so
  existing balances stay settleable when posting is switched off.
- Archived groups accept settlement and compensation writes (history and settlement access are preserved). Former
  members (`LEFT`/`REMOVED`) may propose and respond for **their own** pairs/claims.
- Every write requires `Idempotency-Key` (missing/invalid → `400 BAD_REQUEST`); same key and equivalent body replays
  the stored response; a different body or another operation → `409 IDEMPOTENCY_PAYLOAD_MISMATCH`. Fingerprint
  schemas: `group.settlement.propose.v1`, `group.settlement.{confirm|reject|cancel}.v1`,
  `group.settlement-compensation.propose.v1`, `group.settlement-compensation.{confirm|reject|cancel}.v1`.
- Bodies are strict (`400 VALIDATION_ERROR` with `errors`); money must be a JSON number (read exactly); zero, negative,
  more than two decimals or more than 17 integer digits → `400 INVALID_AMOUNT` (`errors.amount`); malformed JSON →
  `400 BAD_REQUEST`. Writes return `GroupWriteAck` with
  `resourceType:"GROUP_SETTLEMENT"` or `"SETTLEMENT_COMPENSATION"`, `operationId` = the appended transition, `revision`
  = the proposal's new revision, and `receiptId` set **only** on a settlement confirmation (`null` otherwise).
- States: `PENDING` → `CONFIRMED` | `REJECTED` | `CANCELLED` | `INVALIDATED` (terminal). Only `PENDING` can change;
  any other → `409 SETTLEMENT_STATE_INVALID`.

### Proposing
`POST /api/v1/groups/{groupId}/settlements` → `201`. Use a position from
[Positions and balances](#positions-and-balances) (`positionId` and its current `revision`).

Shared pair (`SHARED_PAIR` position):
```json
{"positionId":3,"expectedPositionRevision":2,"debtorMembershipId":11,"creditorMembershipId":10,
 "amount":300.00,"transactionDate":"2026-01-12","description":"UPI"}
```
Business claim (`BUSINESS_CLAIM` position):
```json
{"positionId":8,"expectedPositionRevision":1,"employeeMembershipId":11,"direction":"BUSINESS_TO_EMPLOYEE",
 "amount":1000.00,"transactionDate":"2026-01-12","description":null}
```
- `debtor` is the party who **paid**, `creditor` the party who received. `direction` is `BUSINESS_TO_EMPLOYEE`
  (reimbursement) or `EMPLOYEE_TO_BUSINESS` (an employee returns money, e.g. after a correction credit).
  `description` is optional (≤ 500 characters, blank → `null`).
- Mixing shapes (employee/direction fields with debtor/creditor) → `400 VALIDATION_ERROR`; debtor = creditor or a
  member outside the pair, or an employee other than the claim's → `400 VALIDATION_ERROR`. A position of another
  group or of the other kind → `404 GROUP_POSITION_NOT_FOUND`.
- Who may propose: shared — either member of the pair. Business — the employee (`representedParty:"MEMBER"`) or an
  active owner/admin other than the employee (`representedParty:"BUSINESS"`). An employee may propose only while
  another active owner/admin exists → otherwise `409 BUSINESS_REPRESENTATIVE_REQUIRED` (the owner must appoint an
  admin first). Anyone else → `403 SETTLEMENT_PARTY_REQUIRED` (outsiders `404 GROUP_NOT_FOUND`).
- `expectedPositionRevision` ≠ the position's revision → `409 POSITION_STALE` (reload the position).
- `amount` must not exceed what the named debtor currently owes on that position (`409 SETTLEMENT_EXCEEDS_BALANCE`);
  naming the wrong direction is the same error. Partial amounts are allowed. Pending proposals reserve nothing, so
  several may coexist.

### Responding
`POST /api/v1/groups/{groupId}/settlements/{settlementId}/confirm|reject|cancel` with
`{"expectedRevision":0,"expectedPositionRevision":2}` → `200`.
- Confirm/reject: the counterpart only. Shared — the other member. Business — if the employee proposed, any active
  owner/admin other than the employee; if a representative proposed, the employee (and the proposer must still be an
  active owner/admin, else `409 BUSINESS_REPRESENTATIVE_REQUIRED`: reject and ask for a new proposal). The proposer
  responding → `409 SELF_CONFIRMATION_FORBIDDEN`; the employee confirming their own reimbursement →
  `409 SELF_CONFIRMATION_FORBIDDEN`; any other active member → `403 SETTLEMENT_PARTY_REQUIRED`.
- Cancel: the proposer only (others → `403 SETTLEMENT_PARTY_REQUIRED`).
- Check order: not visible → `404 GROUP_SETTLEMENT_NOT_FOUND`; not pending → `409 SETTLEMENT_STATE_INVALID`; stale
  `expectedRevision` → `409 REVISION_CONFLICT`; the position changed since the proposal or since the caller read it →
  `409 POSITION_STALE`; then authority; on confirm the amount is rechecked (`409 SETTLEMENT_EXCEEDS_BALANCE`).
- Confirmation appends, once: a position revision, a `SETTLEMENT` event (receiver → payer for `amount`, which offsets
  the debt), the receipt with its allocations, and a compensation head at revision 0. Every **other** pending proposal
  on that position becomes `INVALIDATED` (`invalidationCause:"SETTLEMENT_CONFIRMED"`). Two concurrent confirmations
  of the same proposal append once; the loser gets a `409` (`SETTLEMENT_STATE_INVALID`, `REVISION_CONFLICT` or
  `GROUP_WRITE_CONFLICT`); reload and check the state.
- An expense posting, correction or reversal that changes the position invalidates its pending proposals
  (`EXPENSE_CHANGED`). Already confirmed receipts persist: if a later correction lowers what was owed, the pair or
  claim now shows a reverse credit, which can be settled with a new proposal in the opposite direction.
- Balances, positions and `netOutstanding` include settlement and compensation events exactly once; `totalExpense`,
  `expenseCount`, `lifetimePaid` and `lifetimeShare` are unchanged by settlements. No personal ledger is written.

### Compensating a confirmed settlement
- `POST /api/v1/groups/{groupId}/settlements/{settlementId}/compensations` → `201`;
  `{"expectedReceiptRevision":0,"amount":100.00,"transactionDate":"2026-01-15","reason":"Transfer bounced"}`.
  Either party of the receipt may propose (business: the employee or an active owner/admin other than them, as for
  proposals). `reason` is required (1–500 characters). Not yet confirmed → `409 SETTLEMENT_STATE_INVALID`;
  `expectedReceiptRevision` ≠ the receipt's `compensationHead.revision` → `409 REVISION_CONFLICT`; `amount` above the
  uncompensated amount → `409 COMPENSATION_EXCEEDS_RECEIPT`.
- `POST /api/v1/groups/{groupId}/settlement-compensations/{compensationId}/confirm|reject|cancel` with
  `{"expectedRevision":0,"expectedReceiptRevision":0}` → `200`. Same counterpart/self rules and check order as
  settlements (`REVISION_CONFLICT` when the receipt head moved).
- Confirmation rechecks the cap, appends one `COMPENSATION` event (payer → receiver, restoring the obligation the
  receipt had offset), advances the position, increments the head revision and `compensatedAmount`, and invalidates
  pending settlement proposals on the position and other pending compensations of the receipt
  (`COMPENSATION_CONFIRMED`). The original receipt is never changed. Expense changes do not invalidate compensations.

### Reading
- `GET /api/v1/groups/{groupId}/settlements?state=&positionId=&page=&size=` — newest first; `Page<SettlementSummary>`.
  Invalid `state` → `400 BAD_REQUEST`. Active members see every settlement of the group; former members only those
  where they are debtor, creditor, proposer or responder.
- `GET /api/v1/groups/{groupId}/settlements/{settlementId}` — `Settlement`; not visible or another group's →
  `404 GROUP_SETTLEMENT_NOT_FOUND`.
- `GET /api/v1/groups/{groupId}/settlement-compensations/{compensationId}` — `Compensation`; same visibility.

`SettlementSummary`:
`{"id":5,"groupId":1,"positionId":3,"positionKind":"SHARED_PAIR"|"BUSINESS_CLAIM","revision":1,"positionRevision":2,"state":"CONFIRMED","direction":null|"BUSINESS_TO_EMPLOYEE"|"EMPLOYEE_TO_BUSINESS","proposer":{"membershipId":11,"representedParty":"MEMBER"|"BUSINESS"},"debtor":PositionParty,"creditor":PositionParty,"amount":300.00,"transactionDate":"2026-01-12","description":"UPI"|null,"respondedByMembershipId":10|null,"respondedAt":"…"|null,"invalidationCause":null|"SETTLEMENT_CONFIRMED"|"COMPENSATION_CONFIRMED"|"EXPENSE_CHANGED","receiptId":7|null,"compensationHead":CompensationHead|null,"createdAt":"…","updatedAt":"…"}`
— `positionRevision` is the revision the proposal was made against; the business side is a `BUSINESS` `PositionParty`.

`Settlement` = the summary fields (without `receiptId`) plus `"receipt":Receipt|null`, `"compensations":[Compensation,…]`
and `"history":[Transition,…]`.

- `Receipt`: `{"id":7,"groupId":1,"positionId":3,"settlementId":5,"direction":…,"debtor":PositionParty,"creditor":PositionParty,"amount":300.00,"transactionDate":"…","positionRevision":3,"confirmedByMembershipId":10,"confirmedAt":"…","allocations":[ReceiptAllocation,…]}`
  (`positionRevision` = the revision its event produced).
- `ReceiptAllocation`: `{"line":1,"kind":"SETTLED_LOT"|"NETTING_OFFSET","sourceEventId":91,"sourceEventType":"EXPENSE_SHARE","lotEventId":91,"expenseId":21|null,"expenseRevision":0|null,"amount":200.00}`
  — provenance of what the receipt paid: `SETTLED_LOT` rows are the open obligation lots paid oldest first;
  `NETTING_OFFSET` rows are opposite-direction events that had already reduced those lots. `expenseId`/
  `expenseRevision` are null when the source is a compensation event.
- `CompensationHead`: `{"revision":0,"compensatedAmount":0.00,"uncompensatedAmount":300.00}`.
- `Compensation`: `{"id":2,"groupId":1,"positionId":3,"settlementId":5,"originalReceiptId":7,"revision":1,"receiptRevision":0,"positionRevision":3,"state":"CONFIRMED","direction":…,"proposer":Proposer,"debtor":PositionParty,"creditor":PositionParty,"amount":100.00,"transactionDate":"…","reason":"…","respondedByMembershipId":11|null,"respondedAt":…,"invalidationCause":null|"COMPENSATION_CONFIRMED","confirmedPositionRevision":4|null,"createdAt":"…","updatedAt":"…","history":[Transition,…]}`
  (debtor/creditor are the original receipt's).
- `Transition`: `{"id":40,"fromState":null|"PENDING","toState":"PENDING"|…,"revision":0,"actorMembershipId":11|null,"cause":null|"SETTLEMENT_CONFIRMED"|"COMPENSATION_CONFIRMED"|"EXPENSE_CHANGED","createdAt":"…"}`
  (`actorMembershipId` is null for system invalidations). Transitions are append-only.

Example: Bob owes Alice 300. Bob proposes 300 (Bob → Alice); nothing changes until Alice confirms; then the pair is
0.00. If Alice later corrects the expense down so Bob owed only 200, the pair shows Alice owing Bob 100; either of them
proposes a 100 settlement in that direction.

## Group reports and dashboard activity

`GROUP_REPORTS_ENABLED` (default `false`) enables group report reads and the separate dashboard group-activity feed.
The capability `groupReports` is true only when this flag and the group identity/membership capabilities are enabled.
When disabled, these report endpoints return `409 FEATURE_DISABLED`; group expense, balance, and settlement APIs keep
their existing behavior. Migration `V18` adds indexes only.

- `GET /api/v1/groups/{groupId}/reports/summary?fromDate=2026-01-01&toDate=2026-01-31`
- `GET /api/v1/groups/{groupId}/reports/categories?fromDate=2026-01-01&toDate=2026-01-31`

Both require an inclusive `fromDate`/`toDate` ISO date range. Optional filters are `memberMembershipId`,
`groupCategoryId`, and `status` (`POSTED` or `REVERSED`). Member scope selects expenses authored by that member or
including them in the current revision; the paid/share rows then describe the members in those matching expenses.
Unknown group members return `404`. A former member may request only their own member scope.

Expense spend is based on the current effective revision and its transaction date/category. A correction replaces that
revision; correction time is not a second expense. Reversed expenses contribute zero to posted spend. The summary
includes spend/count, author-paid and allocated-share totals, and confirmed settlement/compensation amounts. Pending
settlement or compensation proposals are excluded. Settlement amounts use their own transaction dates and are
independent of expense category/status filters; a member filter limits them to settlements involving that member.
Business summaries additionally distinguish business spend, claimant paid, confirmed reimbursements, confirmed
compensation credits, and net reimbursed. They do not turn reimbursements into income or another expense. Current
business liability and member positions remain available from `/balances` and `/positions`, and are lifetime balances,
not date-scoped report totals.

The category response groups posted effective expense revisions by their retained group-category name (including an
uncategorised row). Both report responses identify `visibility` as `FULL` or `PERSONAL_SLICE`. Former members receive
only their own historical authored/share amounts and settlement participation; group-wide spend/count fields are null
and unrelated members are omitted.

`GET /api/v1/dashboard/group-activity?page=0&size=10` returns recent group expense records in a separate dashboard
section. Pages are zero-based, default to 10 and are limited to 50. It never contributes to personal dashboard totals.
Former members see only their entitled expense participation and do not receive the full expense amount unless they
authored it. This feed is expense activity; use group settlement history for settlement/compensation details.

## Accounts
- `POST /api/v1/accounts`
- `GET /api/v1/accounts`
- `GET /api/v1/accounts/{id}`
- `PUT /api/v1/accounts/{id}`
- `PATCH /api/v1/accounts/{id}/archive`
- `PATCH /api/v1/accounts/{id}/restore`
- `GET /api/v1/accounts/{id}/balance`
- `GET /api/v1/accounts/{id}/statement`

## Categories
- `POST /api/v1/categories`
- `GET /api/v1/categories`
- `GET /api/v1/categories/{id}`
- `PUT /api/v1/categories/{id}`
- `PATCH /api/v1/categories/{id}/deactivate`
- `PATCH /api/v1/categories/{id}/activate`

## Transactions
- `POST /api/v1/transactions`
- `GET /api/v1/transactions`
- `GET /api/v1/transactions/{id}`
- `PUT /api/v1/transactions/{id}`
- `POST /api/v1/transactions/{id}/reverse`
- `GET /api/v1/transactions/recent`

`POST`/`PUT` transactions accept only `EXPENSE`, `INCOME`, `LEND`, `BORROW` and `TRANSFER`.
Server-managed types, including `ON_BEHALF`, `DEBT_PAYMENT`, `GROUP_EXPENSE` and `GROUP_SETTLEMENT`,
are rejected with `400 INVALID_TRANSACTION_TYPE`; correcting or reversing these rows through `/transactions/{id}` returns
`409 TRANSACTION_HAS_DEPENDENCIES` (or `409 TRANSACTION_ALREADY_REVERSED`), and repayments against them return
`400 INVALID_REPAYMENT_TRANSACTION`. Use the personal-operation correction/reverse endpoints and the
personal-debt payment or group-source/reconciliation endpoints instead.
For compatibility, an exact idempotent retry of a previously committed generic group-type request returns its
original stored response; new group-type writes are rejected and same-key payload mismatches still conflict.

### Resolving an uncertain financial write

`POST /api/v1/financial-write-recovery/resolve` requires authentication and the original `Idempotency-Key` header;
it has no request body. It locks the current user using the same lock as financial writes.
`{"outcome":"NOT_APPLIED"}` means no write was recorded and the server permanently fenced that key against
later submission; a new operation must use a new key. Repeating resolution of that key returns the same outcome.
`{"outcome":"RECORDED"}` means the key is occupied, not that the saved body matches it. Retry the original
request with its original key and body to verify the fingerprint and recover its stored response; a different
payload remains a conflict. A timeout, error or lock wait while resolving is inconclusive: keep the original request.
Deploy this endpoint before a frontend using its recovery action. It uses the existing idempotency table and
requires no migration.

With `X-Financial-Contract: 2`, an owner-readable projected group transaction may include `groupSource`:
`{"kind":"EXPENSE","groupId":1,"sourceId":21}` or
`{"kind":"SETTLEMENT","groupId":1,"sourceId":7,"settlementId":5}`. For settlements `sourceId` is the
receipt ID, and `settlementId` identifies the group settlement detail; compensation projections point to the
original receipt and settlement. The field is omitted for legacy rows and if provenance is unavailable.
Group source endpoints independently enforce membership and historical access.

Personal monthly and expense-category reports and the dashboard include the current accepted private group-expense
share once, using its accepted effective date and personal category. Group-only records, business claims without
personal spend, settlements and reimbursements do not add personal expense.

## Capabilities
- `GET /api/v1/capabilities` authenticated; returns
  `{"financialContract":2,"personalExpenseOperations":true|false,"personalDebtPayments":true,"personalOperationPreview":true,  "groupIdentity":true|false,  "groupFinancials":true|false,"groupMembership":true|false,"groupSharedExpenses":true|false,"groupBusinessExpenses":true|false,"groupSettlements":true|false}`.
    `groupIdentity` mirrors `FEATURE_GROUP_IDENTITY`; `groupMembership` is true only when both
    `FEATURE_GROUP_MEMBERSHIP` and `FEATURE_GROUP_IDENTITY` are true. `groupSharedExpenses` is true only when
      `FEATURE_GROUP_SHARED_EXPENSES`, `FEATURE_GROUP_MEMBERSHIP` and `FEATURE_GROUP_IDENTITY` are all true;
      `groupBusinessExpenses` likewise with `FEATURE_GROUP_BUSINESS_EXPENSES`; `groupSettlements` (appended in
      Chunk 14) likewise with `FEATURE_GROUP_SETTLEMENTS`. `groupFinancials` is true only when `groupSharedExpenses`,
      `groupBusinessExpenses` and `groupSettlements` are all true (the complete group money workflow); it was always
      `false` before Chunk 14.

## Personal expense operations (payments on behalf)
- `POST /api/v1/personal-expense-operations` requires `Idempotency-Key`; returns `201`
- `GET /api/v1/personal-expense-operations/{operationId}` owner only, otherwise `404 PERSONAL_OPERATION_NOT_FOUND`
- `GET /api/v1/personal-expense-operations/{operationId}/revisions` owner only
- `POST /api/v1/personal-expense-operations/{operationId}/corrections` requires `Idempotency-Key`; returns `200`
- `POST /api/v1/personal-expense-operations/{operationId}/reverse` requires `Idempotency-Key`; returns `200`
- `POST /api/v1/personal-expense-operations/preview`, `.../{operationId}/corrections/preview`,
  `.../{operationId}/reverse/preview` read-only effect previews; return `200` (see below)

Writes are disabled unless `FEATURE_PERSONAL_OPERATIONS=true` (`409 FEATURE_DISABLED`; nothing is posted).
One request atomically creates one `ON_BEHALF` transaction, its account entries, the reportable own-expense
component and per-person debt origins. Amounts must be exact JSON numbers (not strings), at most 17 integer and
2 fraction digits, never rounded. Unknown fields return `400 VALIDATION_ERROR`. `description` is optional, trimmed,
at most 500 characters. `transactionDate` is required.

`kind=OTHER_PAID_FOR_ME` (someone paid my expense; no MONEY movement):
```json
{"kind":"OTHER_PAID_FOR_ME","attributableAmount":1000.00,"payerPersonAccountId":12,
 "expenseCategoryId":5,"transactionDate":"2026-01-15","description":"Dinner"}
```
Effect: expense +1000 in category 5, PERSON 12 balance -1000 (I owe). `paidAmount`, `ownExpenseAmount`,
`moneyAccountId`, `shares` are rejected for this kind.

`kind=I_PAID_FOR_OTHERS` (I paid from a MONEY account, optionally including my own share):
```json
{"kind":"I_PAID_FOR_OTHERS","paidAmount":1000.00,"ownExpenseAmount":400.00,"moneyAccountId":3,
 "expenseCategoryId":5,"shares":[{"personAccountId":12,"amount":600.00}],"transactionDate":"2026-01-15"}
```
Effect: MONEY 3 -1000 (insufficient-funds policy applies, `409 INSUFFICIENT_BALANCE`), expense +400,
PERSON 12 +600 (receivable). `ownExpenseAmount` may be `0` (paying solely for others); then
`expenseCategoryId` must be omitted, otherwise it is required. `shares` needs 1–50 distinct PERSON accounts,
each amount ≥ 0.01, and `ownExpenseAmount + Σ shares.amount` must equal `paidAmount` exactly.

References must be owned and active: missing/foreign accounts `404 ACCOUNT_NOT_FOUND`, archived
`409 ACCOUNT_ARCHIVED`, a non-PERSON payer/share (including CUSTOM/MONEY) `400 PERSON_ACCOUNT_REQUIRED`, a
non-MONEY paying account `400 MONEY_ACCOUNT_REQUIRED`, missing/inactive category `400 INVALID_CATEGORY`, income
category `400 CATEGORY_TYPE_MISMATCH`. Amount errors are `400 INVALID_AMOUNT`, total/duplicate share errors
`400 INVALID_SPLIT`, kind/field-combination errors `400 INVALID_PERSONAL_COMPONENT`. Same key + same payload
replays the original `201` body byte for byte; same key + different payload (or a key already used by
`/transactions` or `/repayments`) returns `409 IDEMPOTENCY_PAYLOAD_MISMATCH`.

Response `data` (`PersonalOperationResponse`): `operationId`, `transactionId`, `kind`, `revision` (0), `status`
(`POSTED`), `transactionDate`, `paidAmount`, `ownExpenseAmount`, `description`, `components[]`
(`kind` = `MONEY|EXPENSE|PERSON`, `accountId`, `categoryId`, `signedAmount`, `amount`, `debtRef`), `debts[]`
(`debtRef` = `origin:<id>`, `personAccountId`, `originDirection` = `RECEIVABLE|PAYABLE`, `direction`,
`signedOutstanding`, `revision`), `createdAt`, `updatedAt`. Revisions return `revision`, `changeKind`
(`CREATE|CORRECTION|REVERSAL`), `reason`, `before`, `after`, `createdAt`.

### Correcting and reversing an operation
Correction body (`replacement` is a full creation body of the **same** `kind`; a different kind returns
`400 INVALID_PERSONAL_COMPONENT` on `replacement.kind` — reverse and create a new operation instead):
```json
{"expectedRevision":0,"reason":"Amit only owed 400",
 "replacement":{"kind":"I_PAID_FOR_OTHERS","paidAmount":1000.00,"ownExpenseAmount":600.00,"moneyAccountId":3,
  "expenseCategoryId":5,"shares":[{"personAccountId":12,"amount":400.00}],"transactionDate":"2026-01-15"}}
```
Reverse body: `{"expectedRevision":1,"reason":"Duplicate entry"}` (`replacement` is rejected).

`expectedRevision` is the operation `revision` the client last read; a mismatch returns `409 REVISION_CONFLICT`.
`reason` is required, trimmed, at most 500 characters. Unknown fields return `400 VALIDATION_ERROR`. A reversed
operation returns `409 TRANSACTION_ALREADY_REVERSED`. Corrections are blocked while `FEATURE_PERSONAL_OPERATIONS`
is off (`409 FEATURE_DISABLED`); reversal is always allowed, also on archived accounts (like legacy reverse).
Corrections validate the replacement exactly like creation (active owned references, exact split) and apply the
insufficient-funds rule to the net MONEY change; reversal applies it to the compensating MONEY change.

History is append-only. A correction appends `CORRECTION_REVERSAL` entries (dated at the previous operation date)
and `CORRECTION_POST` entries (dated at the new date) at revision N+1, a new reporting component, and for every
person whose debt basis changes one `CORRECTION_ADJUSTMENT` debt event (`replacement basis − current basis`); a
newly added person gets a new `origin:<id>` debt, a removed person's debt is adjusted to a basis of 0. A reversal
appends `REVERSAL` entries and one `REVERSAL_ADJUSTMENT` of `−basis` per debt, and no reporting component.
**Debt payments are never rewritten**: if a debt was partly or fully paid, the adjustment can leave a credit
(the sign of `signedOutstanding` flips), e.g. receivable 600 fully collected then corrected to 400 → outstanding
`-200` (I now owe 200). Settle a credit with the personal-debt payment endpoint. Same key + same body replays the
stored `200` response byte for byte; same key + different body returns `409 IDEMPOTENCY_PAYLOAD_MISMATCH`.
A reversed operation (`status: REVERSED`) has no current effects, so its `components` array is empty; its debts
remain listed with their outstanding amounts.

### Previewing effects (read-only)
- `POST /api/v1/personal-expense-operations/preview` — body: a creation body
- `POST /api/v1/personal-expense-operations/{operationId}/corrections/preview` — body:
  `{"expectedRevision":0,"replacement":{...}}` (`reason` optional here)
- `POST /api/v1/personal-expense-operations/{operationId}/reverse/preview` — body: `{"expectedRevision":1}`

No `Idempotency-Key` is needed and nothing is written or locked. Each preview runs the same validation and the
same arithmetic as the matching write and returns the same errors (`400`/`404`/`409`, including
`REVISION_CONFLICT`, `TRANSACTION_ALREADY_REVERSED`, and `FEATURE_DISABLED` for create/correction previews while
the flag is off), **except insufficient funds**, which is reported in the body instead of rejected. Returns `200`:
```json
{"change":"CORRECTION","kind":"I_PAID_FOR_OTHERS","expectedRevision":0,"transactionDate":"2026-01-15",
 "paidAmount":1000.00,"ownExpenseAmount":600.00,"expenseCategoryId":5,"previousOwnExpenseAmount":400.00,
 "moneyEffects":[],
 "debtEffects":[{"debtRef":"origin:7","personAccountId":12,"change":-200.00,"outstandingBefore":0.00,
   "outstandingAfter":-200.00,"directionAfter":"PAYABLE"}],
 "sufficientFunds":true}
```
`change` is `CREATE|CORRECTION|REVERSAL`; `expectedRevision` and `previousOwnExpenseAmount` are null for a
create. `moneyEffects[]` lists each MONEY account whose balance changes (`accountId`, signed `change`,
`balanceBefore`, `balanceAfter`, `sufficient`); `sufficientFunds` is false when the write would return
`409 INSUFFICIENT_BALANCE`. `debtEffects[]` lists each affected person (`debtRef` null for a debt the write would
create; `change` = new basis − current basis; outstanding before/after include payments already made). The
preview reflects the state at read time; the write re-validates under lock and remains authoritative.

## Personal debts
- `GET /api/v1/personal-debts?personAccountId=&status=OPEN|SETTLED&originKind=DIRECT|GROUP|LEGACY_LOAN&page=0&size=20`
- `GET /api/v1/personal-debts/{debtRef}` owner only; `404 PERSONAL_DEBT_NOT_FOUND` for foreign/unknown/malformed refs
- `GET /api/v1/personal-debts/{debtRef}/summary` returns only `PersonalDebt`, owner only.
- `GET /api/v1/personal-debts/{debtRef}/history?page=0&size=20` returns `{items, page, size, totalElements, totalPages}`; items have the same shape as detail's `history`, ordered by position revision then event ID. Owner only; page ≥ 0, size 1–100.
- `POST /api/v1/personal-debts/{debtRef}/payments` requires `Idempotency-Key`; returns `201`

The list merges direct debts from personal operations (`debtRef` `origin:<id>`) with posted, unreversed legacy
LEND/BORROW loans (`debtRef` `loan:<transactionId>`, signed remaining amount, `revision` null). `GROUP` is reserved
and currently returns no items. Items are ordered by `transactionDate` desc, then `originKind`, `transactionId` desc;
`page` ≥ 0, `size` 1–100, invalid filters `400 VALIDATION_ERROR`. `PersonalDebt`: `debtRef`, `originKind`,
`operationId`, `transactionId`, `personAccountId`, `personAccountName`, `groupId`, `groupPositionId` (null),
`revision` (position revision expected by payments), `sourceRevision` (operation revision), `direction`
(`RECEIVABLE|PAYABLE|SETTLED`, from the current sign), `amount` (current basis; original amount for loans),
`signedOutstanding` (positive = they owe me), `transactionDate`. Detail adds `history[]`: `eventKind`
(`ORIGIN|CORRECTION_ADJUSTMENT|REVERSAL_ADJUSTMENT|PAYMENT`), `signedAmount`, `positionRevision`,
`operationRevision`, `transactionId`, `paymentId`, `effectiveDate`, `createdAt`.

Payment body:
```json
{"expectedRevision":1,"amount":300.00,"moneyAccountId":3,"transactionDate":"2026-12-01","description":"Part"}
```
Direction is derived, never sent: a positive outstanding is collected (`RECEIVED`, MONEY +amount, PERSON −amount);
a negative one is paid (`MADE`, MONEY −amount, PERSON +amount, `409 INSUFFICIENT_BALANCE` if MONEY would go
negative). It posts one `DEBT_PAYMENT` transaction (no category; never income or expense) and one `PAYMENT` debt
event. Errors: stale `expectedRevision` `409 REVISION_CONFLICT`; settled debt or `amount` > |outstanding|
`409 REPAYMENT_EXCEEDS_OUTSTANDING`; money account missing/foreign/archived/not MONEY or equal to the person
`400 REPAYMENT_ACCOUNT_INVALID`; archived person `409 ACCOUNT_ARCHIVED`; amount ≤ 0 or > 2 decimals
`400 INVALID_AMOUNT`; unknown fields `400 VALIDATION_ERROR`; `loan:<id>` `409 USE_LEGACY_REPAYMENT` (use
`/repayments`); `group-origin:<id>` `409 USE_GROUP_SETTLEMENT`. Payments are allowed while
`FEATURE_PERSONAL_OPERATIONS` is off. Response `data` (`DebtPaymentResponse`): `paymentId`, `debtRef`,
`transactionId`, `direction`, `amount`, `moneyAccountId`, `personAccountId`, `transactionDate`, `description`,
`positionRevision`, `debt` (updated `PersonalDebt`), `createdAt`. Payments cannot be corrected or reversed yet.

### Financial contract header
Responses under `/api/v1/` carry `Vary: X-Financial-Contract`. Once a user owns any `ON_BEHALF` transaction,
`GET /transactions`, `/transactions/{id}`, `/transactions/recent` and `/reports/account-statement` require the
request header `X-Financial-Contract: 2`; otherwise they return `409 CLIENT_UPGRADE_REQUIRED` instead of rows an
old client would misread. `/dashboard/recent-transactions` returns that `409` only when its ten returned rows include
an `ON_BEHALF` or `DEBT_PAYMENT` row. With the header, `ON_BEHALF` and `DEBT_PAYMENT` rows
include `operationId`, `ownExpenseAmount` and `components` (`DEBT_PAYMENT`: `MONEY` and `PERSON` components, the
latter with `debtRef`, own expense `0.00`); other rows are unchanged. Monthly/category reports and
dashboard monthly totals count only the current own-expense component of posted `ON_BEHALF` rows, dated at the
operation's current date (never the paid/debt amounts, never debt payments, never as income). Account statements
date each entry by its effective date (correction-reversal entries keep the old date, replacement entries the new
one). `/repayments/outstanding` still covers LEND/BORROW only; `/dashboard/outstanding` and
`/reports/lending-borrowing` keep their loan-only fields unchanged and add `directPersonalReceivable`,
`directPersonalPayable` (sum of positive / absolute sum of negative direct debt outstanding) and
`combinedReceivable`, `combinedPayable` (loan + direct).

## Repayments
- `POST /api/v1/repayments`
- `GET /api/v1/repayments`
- `GET /api/v1/repayments/{id}`
- `GET /api/v1/repayments/outstanding`
- `GET /api/v1/transactions/{transactionId}/repayments`

## Dashboard
- `GET /api/v1/dashboard/summary`
- `GET /api/v1/dashboard/accounts`
- `GET /api/v1/dashboard/recent-transactions`
- `GET /api/v1/dashboard/monthly-summary`
- `GET /api/v1/dashboard/outstanding`

## Reports
- `GET /api/v1/reports/monthly-summary`
- `GET /api/v1/reports/category-summary`
- `GET /api/v1/reports/account-statement`
- `GET /api/v1/reports/lending-borrowing`

The paged account statement adds `entryKind` (`POST`, `CORRECTION_REVERSAL`, `CORRECTION_POST`, or
`REVERSAL`) and `revision` to each item. Its `transactionDate` is the entry's effective date; `createdAt` is the
entry's audit timestamp. Rows are ordered by effective date, original transaction creation time, then entry ID.
Opening and closing balances cover the complete selected period; running balances include earlier pages.
Older clients can ignore the added fields. The updated frontend accepts older responses without them, but cannot
label correction entries until the backend is upgraded.
For PERSON rows, the existing `personMovement` describes movement direction, not the resulting balance:
`RECEIVABLE` means a positive movement (including a payable reduction) and `PAYABLE` means a negative movement
(including a receivable reduction). `runningBalance` is the signed position after that movement.

V20 recovers older ordinary entries from their version snapshots. Missing, malformed, or dateless snapshots are
not guessed: those entry dates remain null, and the statement falls back to the transaction's current date.
The migration logs the count requiring historical review.

## Authentication
Send `Authorization: Bearer <access-token>` for authenticated endpoints. Refresh cookie operations require the `__Host-refresh` HttpOnly Secure SameSite=None cookie and CSRF token. Financial writes require `Idempotency-Key`.
