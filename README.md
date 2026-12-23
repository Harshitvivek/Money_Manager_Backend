# Money Manager Backend

[Payments on behalf and groups engineering specification v1](PAYMENTS_AND_GROUPS_SPEC_V1.md)
is the canonical proposed plan; its new endpoints are not implemented yet.

> **Operator action required:** Credential material was previously committed.
> Removing it from the current configuration does not rotate credentials,
> invalidate sessions, or remove it from Git history. Follow the rotation
> checklist below before using this configuration for a deployment.

Java 21, Spring Boot 4, and Maven are required. The deployment image uses
Eclipse Temurin 21; Java 17 cannot run this application. Use only a verified
disposable database for development and tests.

The personal debt detail screen uses the owner-scoped summary and paged history
reads documented in [API.md](API.md#personal-debts). Deploy the backend before
the frontend that uses them; the existing detail endpoint remains available.

## Configuration

- Set `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, and `JWT_SECRET` explicitly. There are no usable datasource or signing-key defaults. Do not embed credentials in the JDBC URL, which drivers may log. The key must be at least 32 UTF-8 bytes, have at least eight distinct characters, and not repeat a shorter pattern. Generate it with a cryptographically secure random generator (for example, encode 48 random bytes as Base64) and store it directly in an approved secret store. Length and pattern checks cannot prove randomness; never use a password, example, or predictable phrase.
- `JWT_ACCESS_TOKEN_EXPIRY` and `JWT_REFRESH_TOKEN_EXPIRY` both default to `24h`, preserving the previously effective 24-hour lifetimes. Supply explicit units, for example `15m`, `24h`, or `7d`; Spring interprets bare numbers as milliseconds. **Previously ignored expiry environment values now take effect**, including values copied from the old examples. Review them before rollout. Refresh tokens already issued retain their stored expiry; newly issued or rotated tokens use the configured duration.
- OTP is disabled by default (`OTP_ENABLED=false`), so no SMS credentials or `OTP_HASH_SECRET` are needed. OTP mode requires a separate random `OTP_HASH_SECRET` of at least 32 UTF-8 bytes. OTPs have a fixed six-digit length and five-minute lifetime. Pending registrations expire after `PENDING_REGISTRATION_EXPIRY` (default `30m`).
- OTP requests are limited per normalized mobile number and purpose: `OTP_RESEND_COOLDOWN` defaults to `1m`, `OTP_REQUEST_WINDOW` to `1h`, and `OTP_MAX_REQUESTS` to `5`. Verification is limited to five attempts per code. Apply additional IP/device and global rate limits at the gateway to prevent distributed abuse and SMS pumping.
- `PHONE_DEFAULT_REGION` defaults to `ZZ`, requiring international numbers with a country code. Set an ISO 3166-1 alpha-2 region (for example `IN`) to accept national-format numbers for that region.
- `FRONTEND_ALLOWED_ORIGINS` is a comma-separated list of exact origins (current default: `https://localhost:5173`). Use HTTPS origins in production.
- To opt into real OTP delivery, set `OTP_ENABLED=true`, configure `OTP_HASH_SECRET`, set `SMS_PROVIDER=textbelt`, and provide the provider's `SMS_API_KEY`. No `SMS_ENDPOINT` is needed. Check [Textbelt](https://textbelt.com/) for current quotas and terms.
- To check delivery, restart the backend, request a registration OTP for a mobile phone you control using its international number, then submit the received code to complete registration. Money Manager generates and verifies the code; Textbelt only transports it. Provider acceptance is not proof of handset delivery. Confirm [destination support](https://docs.textbelt.com/faq/sending-and-receiving-messages) before rollout.
- The existing `SMS_PROVIDER=http` adapter still requires an HTTPS `SMS_ENDPOINT` and bearer `SMS_API_KEY` and posts JSON containing `mobileNumber` and `message`. `SMS_PROVIDER=noop` is permitted only with the `dev` or `test` profile; it does not deliver or expose OTPs.
- `STORAGE_PROVIDER` and `STORAGE_LOCATION` remain placeholders for a future feature.
- `FEATURE_PERSONAL_OPERATIONS` (default `false`) enables `POST /api/v1/personal-expense-operations` and its `/corrections` endpoint (payments on behalf; see [API.md](API.md)). Migrations `V8` and `V9` are applied regardless of the flag and are additive. Enable writes only after a frontend that sends `X-Financial-Contract: 2` is deployed: once a user has such an operation, legacy transaction list/detail, recent and statement reads without that header return `409 CLIENT_UPGRADE_REQUIRED`. Disabling the flag later blocks new operations and corrections but keeps existing ones readable, reversible and settleable through `POST /api/v1/personal-debts/{debtRef}/payments`.
- `FEATURE_GROUP_IDENTITY` (default `false`) enables opt-in Groups identity activation and exact user lookup (see [API.md](API.md#groups-identity)). While off, activation and lookup return `409 FEATURE_DISABLED`; `GET /api/v1/users/me/group-identity` still reads the caller's state. Migrations `V10`/`V11` are applied regardless and backfill no identities, so every existing user starts inactive for Groups.
- `FEATURE_GROUP_MEMBERSHIP` (default `false`) enables group lifecycle writes: creating groups, roles, ownership transfer, leave/remove, archive/restore, group categories, targeted invitations and invite links (see [API.md](API.md#groups-membership)). It only takes effect together with `FEATURE_GROUP_IDENTITY=true`; otherwise writes, invite-link preview and acceptance return `409 FEATURE_DISABLED` while reads stay available. `GROUP_INVITE_LINK_WINDOW` (default `1m`) and `GROUP_INVITE_LINK_MAX_REQUESTS` (default `10`) limit invite-link preview/accept attempts per user. Migration `V12` is applied regardless and creates no groups.
- `FEATURE_GROUP_SHARED_EXPENSES` (default `false`) enables posting and previewing shared group expenses (see [API.md](API.md#group-shared-expenses)). It only takes effect together with `FEATURE_GROUP_MEMBERSHIP=true` and `FEATURE_GROUP_IDENTITY=true`; otherwise create/preview return `409 FEATURE_DISABLED` while expense, position and balance reads stay available. Enable it in production only together with `FEATURE_GROUP_SETTLEMENTS`, so members never accrue balances they cannot settle in the app. Migration `V13` is applied regardless and creates no expenses.
- `FEATURE_GROUP_BUSINESS_EXPENSES` (default `false`) enables posting and previewing business expenses (employee claims) in `BUSINESS_EXPENSES` groups (see [API.md](API.md#group-business-expenses)). It is independent of `FEATURE_GROUP_SHARED_EXPENSES` and likewise needs `FEATURE_GROUP_MEMBERSHIP=true` and `FEATURE_GROUP_IDENTITY=true`; otherwise create/preview in a business group return `409 FEATURE_DISABLED` while reads stay available. Enable it in production only together with `FEATURE_GROUP_SETTLEMENTS`, so employees never accrue claims the business cannot reimburse in the app. Migration `V14` is applied regardless; it only creates one business entity per existing business group.
- `FEATURE_GROUP_SETTLEMENTS` (default `false`) enables counterpart-confirmed group settlements and their compensations (see [API.md](API.md#group-settlements)). It needs `FEATURE_GROUP_MEMBERSHIP=true` and `FEATURE_GROUP_IDENTITY=true` but not the expense posting flags, so existing balances stay settleable when posting is off; otherwise settlement writes return `409 FEATURE_DISABLED` while reads stay available. The `groupFinancials` capability is true only when shared expenses, business expenses and settlements are all enabled. Migration `V16` is applied regardless and creates no settlements.
- `FEATURE_GROUP_PERSONAL_PROJECTION` (default `false`) gates the complete private group projection and reconciliation surface, including later imports, accepted revisions, settlement receipts and compensation. Keep it false until the compatible frontend and the full lifecycle are verified together in staging; do not treat it as a general Groups toggle.
- `GROUP_REPORTS_ENABLED` (default `false`) enables group date-scoped summary/category reports and the separate dashboard group-expense activity feed (see [API.md](API.md#group-reports-and-dashboard-activity)). It requires `FEATURE_GROUP_MEMBERSHIP=true` and `FEATURE_GROUP_IDENTITY=true`; `GET /capabilities` reports `groupReports` only when all three gates are open. Migration `V18` adds report indexes only. Group reports use effective expense revisions and never add group-only activity to personal totals.
- Groups identity rate limits are per user and stored in the database, so they apply across instances: `GROUP_ACTIVATION_MAX_ATTEMPTS` (default `10`) activation attempts per `GROUP_ACTIVATION_WINDOW` (default `1h`) for a not-yet-activated user, and `GROUP_LOOKUP_MAX_REQUESTS` (default `20`) lookups per `GROUP_LOOKUP_WINDOW` (default `1m`). Durations need explicit units. Apply IP/global limits at the gateway as well.

Spring's higher-precedence properties, including `SPRING_DATASOURCE_URL`,
`SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD`, and
`APP_JWT_SECRET`, can override the corresponding settings above. Avoid
conflicting overrides and verify the actual target before starting.

## Required operator security actions

1. Rotate every database credential, signing key, and other credential that
   was ever used from public source, including OTP or SMS credentials if
   applicable. Use the relevant database, provider, and secret-management
   procedures; source cleanup is not rotation.
2. Plan session invalidation and reauthentication as appropriate. Rotating the
   signing key invalidates existing access tokens, but it does not by itself
   revoke existing refresh sessions.
3. Assess Git history and any copies or releases for exposed material under
   the organization's incident and retention procedures. History has not
   been rewritten.
4. Configure the required deployment variables and review the expiry values
   and exact CORS origins before rollout. None of these operator actions has
   been performed by this source change.

## Authentication

Register with `POST /api/v1/auth/register` using `mobileNumber`, `password`, and `confirmPassword`. A `201` means the account can log in immediately. The number is normalized but ownership is not verified; `mobileVerified` stays `false`. New passwords must contain at least 5 characters, cannot be entirely whitespace, and must not exceed the password encoder's 72 UTF-8 byte limit. There are no uppercase, lowercase, digit, or special-character requirements. Registration, password changes, and password resets use the same policy.

When `OTP_ENABLED=true`, direct registration is disabled and the `register/send-otp`, `register/resend-otp`, and `register/verify-otp` flow is used instead. Accounts created without verification cannot log in or refresh in OTP mode; plan a verification migration before switching an existing deployment back on. Without OTP, someone can register a number they do not own.

For browser clients, first call `GET /api/v1/auth/csrf` with credentials enabled. Retain the returned `data.token` in memory and send it as `X-CSRF-TOKEN` along with the CSRF cookie on login, refresh, logout, and logout-all. Login accepts `mobileNumber` and `password`, returns an access token and profile in the response envelope, and sets a Secure, HttpOnly refresh cookie. Use `Authorization: Bearer <access-token>` for protected endpoints. Refresh rotates the cookie; replaying a revoked refresh token revokes all refresh sessions for that user. Logout revokes the cookie's session; logout-all requires a bearer token and revokes all sessions. Cookie-based requests require HTTPS and a browser configuration that permits the relevant cookies; the frontend must send credentials on cross-origin requests.

Forgot-password recovery is disabled while OTP is off. `POST /api/v1/auth/change-password` remains available with a bearer token, `currentPassword`, `newPassword`, and `confirmPassword`. Logout-all, password change, and password reset atomically revoke all refresh sessions and invalidate previously issued access tokens for that user. Single-session logout still revokes only its refresh cookie; its existing access token remains valid until expiry. Already authenticated in-flight requests may complete.

Migration `V19` adds a persistent per-user authentication version. On upgrade, access tokens without this version are rejected; an existing unrevoked refresh session may refresh to obtain a versioned access token, otherwise the user must sign in again. Apply the migration before starting upgraded application instances and drain old instances before relying on revocation: old instances neither enforce versions nor issue versioned tokens. Mixed-version traffic can reject tokens or bypass the new access-token revocation guarantee.

`GET /api/v1/health` and the explicitly listed authentication endpoints are public; all other endpoints require a valid access token.

## User Profile

`GET /api/v1/users/me` returns the authenticated user's ID, mobile number, verification and account status, creation time, last successful login time, and display name. `lastLoginAt` is null until a successful login is recorded; existing accounts are not backfilled.

`PUT /api/v1/users/me` accepts only `{"displayName":"Alice Smith"}`. The name is required, must be at most 100 characters, and may contain letters, combining marks, digits, spaces, periods, commas, apostrophes, and hyphens. Leading and trailing spaces are trimmed. Other fields are rejected, and both endpoints derive ownership solely from the bearer token.

### Groups identity

Groups are optional. Registration, login and the profile are unchanged, and a user is inactive for Groups until they call `POST /api/v1/users/me/group-identity` with `{"username":"alice_01"}` (requires `FEATURE_GROUP_IDENTITY=true`). Activation atomically reserves the lowercase-normalized username and generates a random, immutable user code (`U` plus 26 Crockford-base32 characters) and a separate random, immutable opaque reference (`groupUserRef`, `gu_` plus 26 characters) that later invitation APIs will use to target a user; it either fully succeeds or writes nothing. Usernames are 3–30 ASCII letters, digits or underscores starting with a letter, some system names are reserved, and all three values are immutable in this release. The user code and reference are public identifiers, not passwords, session tokens or invitation tokens. After activation, the caller's profile display name is shown to users who look them up exactly by username or user code (`POST /api/v1/group-users/lookup`); mobile numbers, IDs, accounts and balances are never returned. There is no directory or prefix search. See [API.md](API.md#groups-identity).

With `FEATURE_GROUP_MEMBERSHIP=true`, an activated user can create a `SHARED_EXPENSES` or `BUSINESS_EXPENSES` group in INR (type and currency are immutable) and becomes its owner. Owners appoint or demote admins and transfer ownership; owners and admins manage ordinary members, categories, targeted invitations (by exact username, user code or `groupUserRef`, accepted or declined by the recipient) and seven-day invite links whose random code is shown once and stored only as a hash. Accepting a link is explicit consent; a removed member needs a new targeted invitation. The owner must transfer ownership before leaving. Archiving blocks lifecycle changes until the owner restores the group. Memberships, invitations, links and audit events are never hard-deleted; leaving and rejoining reuse the same membership. Shared expenses, business expenses and settlements are described below.

With `FEATURE_GROUP_SHARED_EXPENSES=true` as well, an active member of a `SHARED_EXPENSES` group can post a shared expense that they paid themselves, split `EQUAL`, `EXACT` (amounts summing exactly to the total) or `PERCENT` (up to four decimals summing to 100.0000) across selected active members; the payer may be left out. Equal and percentage splits are rounded to the paisa by largest remainder with ties to the lowest membership ID, and `POST .../expenses/preview` returns the canonical shares and rounding explanation without writing anything. Each positive share owed by another member becomes a directed obligation that nets only within that member pair in that group; group balances always sum to zero. Posting is idempotent and atomic and never writes a personal ledger. Author corrections and reversals and counterpart-confirmed settlements are described below; personal account linking is not implemented yet (see [API.md](API.md#group-shared-expenses)).

With `FEATURE_GROUP_BUSINESS_EXPENSES=true`, an active member (including the owner or an admin) of a `BUSINESS_EXPENSES` group can post an expense they paid for the business. It is recorded immediately without approval: business spend increases by the full amount and the group's stable business entity owes that member the full amount; colleagues receive no share. Balances report each employee's outstanding claim and the business's total liability, and state that member balances are offset by the business entity (business net plus member nets is zero). Removed or departed employees keep their own claims without seeing unrelated activity, and archiving requires another active owner/admin to represent the business for each open claim. No personal expense or income is created; reimbursement is a counterpart-confirmed settlement (below) and private employee-account linking is not implemented yet (see [API.md](API.md#group-business-expenses)).

With `FEATURE_GROUP_SETTLEMENTS=true`, the parties of a group pair or business claim record payments made outside the app. In a shared group either member of the pair proposes and only the other confirms or rejects; in a business group the employee or an active owner/admin other than the employee proposes and the counterpart confirms, so nobody confirms their own reimbursement (a sole owner/admin claimant must appoint another admin first). A proposal changes no balance and reserves nothing; confirmation revalidates the current position, rejects overpayment and appends exactly one settlement event and an immutable receipt with oldest-first allocation provenance. Partial settlement is allowed. Expense corrections invalidate pending proposals on the affected positions; confirmed receipts persist, so a later correction can leave a reverse credit that is settled in the opposite direction. A mistaken confirmed settlement is offset by a compensation, capped at the uncompensated amount and confirmed by the counterpart; the original receipt is never edited. Former members settle their own obligations and archived groups stay settleable. Nothing is written to any personal ledger (see [API.md](API.md#group-settlements)).

With `GROUP_REPORTS_ENABLED=true`, active members can view date-scoped group summaries and category reports with member, group-category and status filters. Totals use current effective expense revisions; settlement and compensation amounts use their own transaction dates. Former members receive a restricted personal slice. The dashboard adds a separate, paginated group-expense activity section that never changes personal account totals (see [API.md](API.md#group-reports-and-dashboard-activity)).

## Accounts

All account endpoints require a bearer token and use its user ID for ownership. Create an account with `POST /api/v1/accounts`, for example `{"name":"Cash","accountGroup":"MONEY","accountType":"CASH","openingBalance":100.00,"description":"Daily use"}`. Money accounts require type `CASH`, `BANK`, `WALLET`, or `OTHER` and a nonnegative opening balance. `PERSON` and `CUSTOM` accounts have no type; a positive person balance means they owe the user, and a negative balance means the user owes them. Custom accounts are tracking-only and require a zero opening balance. Amounts are JSON numbers with at most 17 integer and two decimal digits. Names are unique per user and group, including archived accounts, after trimming, Unicode normalization, and lowercasing.

`GET /api/v1/accounts` accepts `accountGroup`, `accountType`, `status`, `search`, `page`, `size`, `sortBy`, and `sortDirection`. Pages are zero-based, default to 20 items, and are limited to 100. Sort fields are `id`, `name`, `accountGroup`, `accountType`, `status`, `openingBalance`, `createdAt`, and `updatedAt`; the default is `createdAt` descending. Status may be `ACTIVE` or `ARCHIVED`; omitting it includes both.

Use `GET /api/v1/accounts/{id}` to retrieve an account, `PUT /api/v1/accounts/{id}` to update its name and description, and `PATCH /api/v1/accounts/{id}/archive` or `/restore` to change its status. Group, type, and opening balance are fixed at creation; the API does not directly edit balances or provide permanent deletion. `GET /api/v1/accounts/{id}/balance` returns opening balance plus all signed ledger entries. `/statement` includes the entries, their revision and entry kind, and the resulting current balance.

## Categories

New registrations receive ten expense categories (Food, Grocery, Transportation, Shopping, Rent, Medical, Education, Bills, Entertainment, Other) and four income categories (Salary, Business, Interest, Other). The reusable initializer adds missing defaults without duplicating or reactivating existing ones. Existing users' categories are preserved by the migration; defaults are not automatically backfilled for them.

`POST /api/v1/categories` and `PUT /api/v1/categories/{id}` accept `{"name":"Food","type":"EXPENSE"}`. Types are `EXPENSE` and `INCOME`; names are required, limited to 100 characters, trimmed, and case-insensitively unique per user and type, including inactive categories. A name can exist in both types. The update replaces both name and type; status changes use the separate endpoints.

`GET /api/v1/categories` accepts `type`, `status`, `search`, `page`, `size`, `sortBy`, and `sortDirection`. Pages are zero-based, default to 20 items, and are limited to 100. Sort fields are `id`, `name`, `type`, `status`, `createdAt`, and `updatedAt`; the default is `createdAt` descending. Status may be `ACTIVE` or `INACTIVE`; omitting it includes both. Use `GET /api/v1/categories/{id}` to retrieve either active or inactive categories, and `PATCH /api/v1/categories/{id}/deactivate` or `/activate` to change status. No permanent deletion endpoint is provided.

All category operations use the bearer-token user ID. Inactive categories remain retrievable for historical display, but cannot be used for a new posting or correction. A category's type cannot be changed after it has appeared in a transaction, including an earlier revision.

## Transactions And Ledger

All transaction APIs require a bearer token. Every `POST /api/v1/transactions`, `PUT /api/v1/transactions/{id}`, and `POST /api/v1/transactions/{id}/reverse` requires an `Idempotency-Key` header containing 1-128 ASCII letters, digits, `.`, `_`, `:`, or `-`. Keys are scoped to the user across all financial operations. Retrying the same operation and normalized payload returns the originally recorded result; reusing the key for a different operation or payload returns a conflict. Retain the same key across retries and use a new key for each new action.

The configured CORS allowlist permits `Idempotency-Key` for allowed origins.

Creation and full-replacement updates accept `type`, a positive JSON number `amount` (up to 17 integer and two decimal digits), ISO `transactionDate`, optional `description` (500 characters) and `notes` (2000 characters), and the following type-specific fields:

- `EXPENSE`: `sourceAccountId` for a money account and `categoryId` for an expense category.
- `INCOME`: `destinationAccountId` for a money account and `categoryId` for an income category.
- `LEND`: `sourceAccountId`, `personAccountId`, and optional ISO `dueDate`.
- `BORROW`: `destinationAccountId`, `personAccountId`, and optional ISO `dueDate`.
- `TRANSFER`: distinct money-account `sourceAccountId` and `destinationAccountId`.

All referenced accounts and categories must belong to the authenticated user. Money accounts cannot go negative; person balances can be positive or negative. Custom accounts cannot be used in financial transactions. Each posting creates signed ledger entries atomically. Edits append compensation and replacement entries and save a snapshot of the prior transaction revision; reversals append compensation and mark the original reversed. Existing entries are never removed, and reversal is rejected if its net effect would overdraw a money account. Archived accounts cannot be used in new postings or replacements, but prior postings on them can still be reversed. Transactions with registered financial dependencies cannot be edited or reversed until those dependencies are resolved. No transaction deletion endpoint is provided.

`GET /api/v1/transactions` accepts `type`, `accountId`, `categoryId`, `fromDate`, `toDate`, `minAmount`, `maxAmount`, `search`, `page`, `size`, `sortBy`, and `sortDirection`. Date bounds are inclusive; account filtering includes accounts appearing in earlier corrections. Pages are zero-based, default to 20 items, and are limited to 100. Sort fields are `id`, `type`, `amount`, `transactionDate`, `status`, `createdAt`, and `updatedAt`, defaulting to `transactionDate` descending. `GET /api/v1/transactions/{id}` retrieves one transaction; `GET /api/v1/transactions/recent` returns the newest transaction dates with an optional `size` (default 10, maximum 100). Posted and reversed transactions are both included.

Future financial modules must acquire the same user and transaction locks, lock all affected accounts in ID order, verify active account and category status where creating new activity, and append their ledger entries atomically. Dependencies must be registered against the original transaction while holding its lock, so corrections and reversals cannot race with dependent activity.

## Repayments

`POST /api/v1/repayments` requires a bearer token and `Idempotency-Key`, using the same user-wide key namespace and format as other financial writes. It accepts `{"originalTransactionId":101,"amount":3000,"accountId":1,"transactionDate":"2026-11-28","description":"Partial repayment"}`. The amount must be positive with at most 17 integer and two decimal digits. The service derives `REPAYMENT_RECEIVED` for a LEND and `REPAYMENT_MADE` for a BORROW; clients cannot provide a direction. The selected money account and original person account must be active and owned by the user. Money accounts cannot be overdrawn. Reusing the same key and payload returns the original repayment; a different payload or financial operation with the same key returns `DUPLICATE_REPAYMENT_REQUEST`.

`GET /api/v1/repayments` lists the user's repayments, `GET /api/v1/repayments/{id}` retrieves one, and `GET /api/v1/transactions/{transactionId}/repayments` lists repayments for a user-owned loan. These endpoints use zero-based `page` and `size` (default 20, maximum 100), ordered by repayment date and ID descending.

`GET /api/v1/repayments/outstanding` returns posted LEND and BORROW transactions, including fully repaid loans, with original amount, total repaid, remaining amount, person account, dates, and status `ACTIVE`, `PARTIALLY_REPAID`, or `FULLY_REPAID`. It supports `type`, `personAccountId`, `status`, exact ISO `dueDate`, `overdue`, `page`, and `size`. A loan is overdue only when it has a remaining balance and its due date is before the current UTC date; `overdue=false` includes fully repaid loans and loans without a due date. Reversed original loans are excluded.

Repayment records, transactions, ledger entries, and dependency records are committed together. After a repayment, the original loan and its linked repayment transaction cannot be edited or reversed directly; a future correction workflow must maintain both ledger and outstanding history. No interest calculation or installment schedule is implemented.

### Personal debts

Debts created by payments on behalf are listed together with legacy loans by `GET /api/v1/personal-debts` and settled, partially or fully, by `POST /api/v1/personal-debts/{debtRef}/payments` against an owned active money account (direction derived from the outstanding sign, overpayment rejected, `expectedRevision` required). Legacy loans (`loan:<id>`) keep using `POST /api/v1/repayments`. Correcting or reversing a payment-on-behalf operation appends adjustments and never rewrites earlier payments, so a settled debt can turn into a credit that is then settled the same way. See [API.md](API.md#personal-debts).

Before posting, clients can call the read-only preview endpoints (`POST /api/v1/personal-expense-operations/preview`, `.../{id}/corrections/preview`, `.../{id}/reverse/preview`). They apply the same validation and arithmetic as the write and return the money, expense and debt effects with before/after amounts. They need no idempotency key, take no locks and write nothing; insufficient funds is reported as `sufficientFunds: false` rather than rejected.

## Reports

`GET /api/v1/reports/monthly-summary?year=2026&month=1` reports posted income and expense transaction totals and count for a UTC calendar month. `GET /api/v1/reports/category-summary` requires `type` (`INCOME` or `EXPENSE`) and inclusive ISO `fromDate` and `toDate` parameters and returns category totals, counts, and percentages of the report total.

`GET /api/v1/reports/account-statement` requires `accountId`, `fromDate`, and `toDate`, with zero-based `page` and `size` (default 20, maximum 100). Opening balance is the account opening balance plus entries effective before the period. Each item contains its entry kind and revision, effective date, audit creation timestamp, debit, credit, signed movement, transaction data, and running balance. The report orders by effective date, original transaction creation timestamp, and entry ID. Closing balance includes all entries from the entire selected inclusive period. For PERSON accounts, positive movement increases the receivable direction or reduces a payable; negative movement increases the payable direction or reduces a receivable. The sign of the running balance, not the movement, determines the remaining position.

Migration `V20` backfills ordinary entries from immutable transaction-revision snapshots: correction and reversal undo entries use the preceding version's date, and replacement entries use their own version's date. Existing populated dates are untouched. Drain old backend instances and pause ordinary financial writes until the migration and upgraded backend are running; an old writer could otherwise insert undated entries during or after the backfill. If an old snapshot is missing, invalid, or lacks a valid transaction date, the entry remains undated and statements use the transaction's current date as a fallback; those historical dates cannot be reconstructed reliably and the migration logs the count. Operators should review such entries before relying on historical period balances.

`GET /api/v1/reports/lending-borrowing` summarizes original lend/borrow transactions and valid posted repayments. Optional filters are `personId`, `type`, `status`, `dueDate`, and `overdue`, plus `page` and `size`. Individual outstanding records include original amount, repaid amount, remaining amount, person account, dates, status, and overdue state. Report DTOs contain primitive and structured values suitable for future CSV, Excel, or PDF rendering without additional export libraries.

## Dashboard

All dashboard endpoints require a bearer token. `GET /api/v1/dashboard/summary` returns money, receivables, payables, net financial position, and income and expenses for the current UTC calendar month. Money and person totals use opening balances plus ledger entries, including archived accounts; custom tracking accounts are excluded. Person receivables and payables are calculated from each person's net balance.

`GET /api/v1/dashboard/accounts` returns money and person accounts separately with their current ledger balances and status. `GET /api/v1/dashboard/recent-transactions` returns up to ten transactions ordered by transaction date, creation timestamp, and ID descending, including reversed transactions with their status and related names.

`GET /api/v1/dashboard/monthly-summary` accepts optional `year` (1-9999) and `month` (1-12), each defaulting to the current UTC value. It includes only posted income and expense transactions whose transaction dates fall within the selected calendar month. Transfers, loans, repayments, and reversed transactions are excluded.

`GET /api/v1/dashboard/outstanding` summarizes posted loans and valid repayments by direction. Its receivable and payable totals are loan amounts less repayments, without netting opposite-direction loans or including person-account opening balances; therefore they can differ from the net person balances in the summary. The additive fields `directPersonalReceivable`, `directPersonalPayable`, `combinedReceivable`, and `combinedPayable` add debts from payments on behalf (the same fields are added to `GET /api/v1/reports/lending-borrowing`).

## Database

Flyway manages schema changes through versioned scripts in `src/main/resources/db/migration`. Hibernate validates the schema and does not create or alter tables. MySQL 8.0.16 or later is required for enforced account check constraints.

Migrations:
- `V1`: initial baseline.
- `V2`: users, pending registrations, OTP, refresh tokens, categories.
- `V3`: display name and last-login fields.
- `V4`: accounts and account constraints.
- `V5`: category status and timestamps.
- `V6`: transactions, ledger entries, revisions, write idempotency, dependencies.
- `V7`: repayments and repayment foreign keys.
- `V8`: payments on behalf (`ON_BEHALF` type, entry effective dates, personal operations, revisions, reporting components, debt origins/events, idempotency response storage).
- `V9`: personal debt payments (`DEBT_PAYMENT` type, `PAYMENT` debt event kind, `personal_debt_payments`).
- `V10`: optional Groups identity (`group_identities` with unique username and user code; `group_identity_rate_limits`). No rows are backfilled.
- `V11` (Java migration `src/main/java/db/migration/V11__group_user_reference.java`): adds the unique, immutable, random opaque `group_user_ref` to `group_identities`; any identity activated before V11 receives a fresh random value.
- `V12`: Groups membership and lifecycle (`expense_groups`, `group_memberships` with one-owner and one-membership-per-user constraints, `group_categories`, `group_invitations`, `group_invite_links` storing only code hashes, append-only `group_audit_events`) and adds the `INVITE_LINK` rate-limit scope. No rows are backfilled.
- `V13`: group shared expenses (`group_expenses`, append-only `group_expense_revisions`, `group_expense_allocations`, pairwise `group_positions` with ordered-pair uniqueness, append-only `group_financial_events` carrying obligation provenance). No rows are backfilled.
- `V14`: business expenses (`group_business_entities`, one per business group and backfilled for existing ones; `expense_kind`, business entity and claimant on expenses and revisions; `BUSINESS_CLAIM` positions unique per entity and employee; `BUSINESS_CLAIM` events with the business on exactly one side). V13 objects are extended additively.
- `V15`: group expense corrections and reversals (`SHARE_ADJUSTMENT`/`CLAIM_ADJUSTMENT` financial events, a per-position event key and revision change-kind checks). Earlier history is unchanged.
- `V16`: group settlements (`group_settlements`, immutable `group_settlement_receipts` with `group_settlement_receipt_allocations` provenance, `group_receipt_compensation_heads`, `group_settlement_compensations`, append-only `group_settlement_transitions`; `group_financial_events` gains nullable settlement receipt/compensation references and the `SETTLEMENT`/`COMPENSATION` event types, so `expense_id`/`expense_revision` become nullable for those rows only). No rows are backfilled.
- `V19`: persistent user authentication version for access-token revocation.
- `V20`: backfills recoverable ordinary-entry effective dates from transaction revision snapshots.

Tables: `users`, `pending_registrations`, `otp_verifications`, `refresh_tokens`, `categories`, `accounts`, `financial_transactions`, `account_entries`, `transaction_revisions`, `financial_write_requests`, `transaction_dependencies`, `financial_transaction_categories`, `repayments`, `personal_operations`, `personal_operation_revisions`, `personal_reporting_components`, `personal_debt_origins`, `personal_debt_events`, `personal_debt_payments`, `group_identities`, `group_identity_rate_limits`, `expense_groups`, `group_memberships`, `group_categories`, `group_invitations`, `group_invite_links`, `group_audit_events`, `group_expenses`, `group_expense_revisions`, `group_expense_allocations`, `group_positions`, `group_financial_events`, `group_settlements`, `group_settlement_receipts`, `group_settlement_receipt_allocations`, `group_receipt_compensation_heads`, `group_settlement_compensations`, `group_settlement_transitions`.

## Local Setup

1. Install JDK 21 and Maven 3.10+.
2. Copy `.env.example` to `.env`; never commit populated secrets.
3. Set `DB_URL`, `DB_USERNAME`, and `DB_PASSWORD` for a disposable local MySQL database. For MySQL in Compose, the backend container can use `jdbc:mysql://mysql:3306/money_manager`; a backend running on the host can use the exposed local port, `jdbc:mysql://127.0.0.1:3307/money_manager`.
4. Set a separate cryptographically random `JWT_SECRET`; generate `OTP_HASH_SECRET` only when enabling OTP. Do not print or commit either value.
5. After verifying the target database and overrides, run `mvn spring-boot:run`. The project-root `.env` is loaded automatically; restart after changing it.
6. Run `mvn test` in a separate clean process. The `test` profile uses disposable in-memory H2 and test-only keys from [application-test.properties](src/test/resources/application-test.properties). Ensure `.env` is absent or contains only disposable settings, and clear higher-precedence datasource and secret overrides from the process environment and JVM system properties; they can otherwise override the test profile.

Chunk 19 regression results and remaining verification gaps are recorded in
[CHUNK_19_REGRESSION.md](CHUNK_19_REGRESSION.md).
The staged release checklist is in [DEPLOYMENT_RUNBOOK.md](DEPLOYMENT_RUNBOOK.md).

## Console Logging

Application logs go to the console. Each request that reaches the application records its HTTP method, matched route template (or `unmatched`), status, and duration. Use the `X-Request-Id` response header to find related log entries.

Set `APP_LOG_LEVEL=DEBUG` in the project-root `.env` and restart for application error codes and diagnostic exception frames. The default is `INFO`; client errors are logged at `WARN` and server errors at `ERROR`. Request diagnostics omit query strings, bodies, and incoming header values. Requests rejected by Tomcat before reaching the application are logged separately by Tomcat.

## Docker

Docker builds use Eclipse Temurin 21 because this repository uses Java 21 and Spring Boot 4; Java 17 cannot run this artifact.

For a disposable local stack, populate the required variables above and
`MYSQL_ROOT_PASSWORD` in `.env`, choose the Compose-internal `DB_URL`, and run
`docker compose up --build`. MySQL persists its data in a named volume.
Changing the environment variables after the volume has been initialized does
not rotate the existing database users; follow the database's rotation
procedure. OTP and SMS delivery are disabled by default.

API inventory is in [API.md](API.md).

## Postman end-to-end tests

Import [the Money Manager collection](postman/Money-Manager.postman_collection.json) into Postman. Use a disposable database or test account: the collection changes passwords and creates permanent financial history.

1. Select a local Postman environment. Set `baseUrl` to the backend's **HTTPS origin** without `/api/v1` or a trailing slash. The default `https://localhost:8443` is an example, not a server started by Compose. Use a trusted TLS proxy or a TLS-enabled backend; plain HTTP cannot reliably exercise the Secure refresh and CSRF cookies. Leave Postman's cookie jar enabled.
2. Set local values for `mobileNumber` (an unused E.164 number you control), `password`, and `changedPassword`. The two passwords must differ and each must have at least 5 characters, cannot be entirely whitespace, and must not exceed 72 UTF-8 bytes. Do not share the environment, tokens, passwords, or OTPs.
3. Use `OTP_ENABLED=false`. Run folder 01 for direct registration and checks that OTP endpoints are disabled, or skip it for an existing test account.
4. Run folder 02 for login, refresh, and the financial workflow. It checks closing balances of 985 (bank), 25 (wallet), and 90 (contact).
   Authenticated requests send `X-Financial-Contract: 2`.
   - Optionally run folder 02a right after 02, against a disposable backend started with `FEATURE_PERSONAL_OPERATIONS=true`. It previews and posts payments on behalf, checks exact replay, the changed-payload conflict, split validation and the old-client `409`, and expects balances of 885 (bank) and 120 (contact).
   - To run 02a again, first run 02 again: 02 creates the fresh accounts, and the new idempotency-key prefix, that 02a needs.
   - Optionally run folder 02b right after 02a. It settles the contact's debt (partial payment, exact replay, overpayment and legacy-loan redirects), previews and corrects the operation after the payment, settles the remainder, previews and reverses the contact-paid operation, and expects balances of 915 (bank) and 90 (contact). Re-run 02 and 02a before running 02b again.
   - Optionally run folder 02c after 02, against a disposable backend started with `FEATURE_GROUP_IDENTITY=true`. It activates Groups for the test account (a permanent, immutable username), checks keyed replay, same-name retry, immutability, exact lookups and that a prefix finds nothing. Re-running it on an already-activated account expects `200` instead of `201`.
   - Optionally run folder 02d after 02c, with `FEATURE_GROUP_MEMBERSHIP=true` as well. It creates a single-member test group (groups are never deleted), checks keyed replay and payload mismatch, revision conflicts, a category, invite-link creation/listing/preview/self-acceptance/revocation, the owner leave guard, and archive/restore.
   - Optionally run folder 02e after 02d, with `FEATURE_GROUP_SHARED_EXPENSES=true` as well. In the single-member test group it previews and posts a shared expense, checks keyed replay and payload mismatch, the payer/personal-posting/split rejections, reads the expense, and confirms there are no positions and balances are zero.
   - Optionally run folder 02f after 02e, with `FEATURE_GROUP_BUSINESS_EXPENSES=true` as well. It creates a second, BUSINESS_EXPENSES test group, previews and posts a 1,000.00 claim, checks keyed replay and payload mismatch, rejects split fields on the business claim and claimant fields on the shared group, reads the claim, confirms one BUSINESS_CLAIM position where the business owes the claimant, checks that business liability offsets member balances to zero, and confirms that a sole owner with an open claim cannot archive (`BUSINESS_REPRESENTATIVE_REQUIRED`).
   - Optionally run folder 02h after 02f, with `FEATURE_GROUP_SETTLEMENTS=true` as well. With the single test account it checks the `groupSettlements` capability, the empty settlement list, the invalid state filter, the missing `Idempotency-Key`, the mixed shared/business body rejection, that a sole owner cannot propose their own reimbursement (`BUSINESS_REPRESENTATIVE_REQUIRED`), an unknown settlement (`404`), and that the claim liability is unchanged. Confirmation needs a second account as counterpart and is covered by the automated tests.
5. Run folder 03 for session revocation and password changes. It restores the original password before logout. Clear sensitive local variables and cookies afterwards.