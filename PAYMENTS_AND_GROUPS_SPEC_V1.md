# Payments on Behalf and Groups: Engineering Specification v1.0

Status: **proposed implementation contract.** Chunk 03 (personal payments on
behalf: `POST/GET /personal-expense-operations`, `GET /capabilities`, the
`X-Financial-Contract: 2` read gate and migration `V8`) and Chunk 04 (personal
debt payments, operation correction/reversal, `/personal-debts`, read-model
updates and migration `V9`) and Chunk 06 (optional Groups activation and exact identity lookup, migrations
`V10` and `V11`) are implemented as recorded in the
[Chunk 03 handoff](#chunk-03-handoff), the [Chunk 04 handoff](#chunk-04-handoff),
the [Chunk 06 handoff](#chunk-06-handoff-implemented-optional-groups-activation-and-public-identity)
and [API.md](API.md); everything else remains proposed. Owner: the backend repository,
which holds this single canonical copy. Both repository READMEs link to it;
the frontend's GitHub link becomes available when this backend file is
published. Version changes are made here and both links are checked together.

Inputs: the supplied final plan and Chunk 01 instructions, plus the user's
clarifications on 2026-11-30. Endpoint names, table names, DTOs, error codes,
feature flags, and engineering choices below are proposals for the later
chunks, not statements about the deployed API. The existing
[API inventory](API.md) remains authoritative for currently implemented
endpoints. Do not use production data as a test fixture.

## 1. Audited starting point and baseline

The findings and check results in this section describe the audited Chunk 01
baseline. Chunk 02 removes the current datasource/signing literals, requires
explicit configuration, and aligns the CORS test. Credential rotation,
session invalidation, Git-history assessment, and deployment remain external
operator actions; see the [backend README](README.md).

| Item | Observed state |
| --- | --- |
| Backend | `main` at `8f82d4ec0762644fe6ea77e6c575cf0297d540d5`; clean worktree before this chunk. Java 21 and Spring Boot 4.0.0 are specified in `pom.xml`; Maven, MySQL, Flyway, JPA, Spring Security, JWT and `BigDecimal` are in use. |
| Frontend | `main` at `f73d30ddb9ea61e2e3c39ee704c97e24f79b11ba`; clean worktree before this chunk. React 19, Vite 7, JavaScript/JSX, Tailwind 4 and the existing libraries in `package.json` remain the stack. |
| Instructions | No applicable `AGENTS.md` was found in the workspace, repository roots, or source/test/Postman trees. |
| Database | Flyway V1-V7 exist. V2 creates users/auth/categories, V3 profile fields, V4 accounts, V5 category lifecycle, V6 transactions/entries/revisions/idempotency/dependencies, and V7 repayments. Hibernate validates the schema. |
| API and collection | Current profile is `/api/v1/users/me`; no group API exists. The checked-in Postman collection contains 72 requests covering the existing flows, not groups. Its generator is `postman/build-collection.cjs`. Do not add proposed requests to the collection until their controllers exist. |
| UI | Accounts, transactions, repayments, reports, profile and dashboard already exist. There is no Groups route. The PWA caches the static shell, not financial API responses. |
| Authentication | Bearer JWT protects non-public routes. Refresh and CSRF cookies are Secure/HttpOnly; the existing CSRF matcher protects the listed cookie-authentication POSTs. CORS already allows `Idempotency-Key`. Preserve these rules and exact-origin credentialed CORS. |
| Ledger | `TransactionService` locks the user, then the original transaction when applicable, then accounts in ID order, then the category. It appends account entries, snapshots revisions and uses a user-wide idempotency table. Legacy idempotency records save the result DTO, not the HTTP status or original envelope timestamp. `CUSTOM` accounts are tracking-only. |
| Reports and loans | Monthly/category reporting selects `EXPENSE`/`INCOME` and sums `financial_transactions.amount`; loan outstanding and repayments accept only `LEND`/`BORROW`. Account statements currently join entries to the transaction's current date. |
| Client precision/recovery | Financial responses use `lossless-json`; request amounts and IDs use `LosslessNumber`; `currency.js` uses decimal strings and `BigInt` for exact comparison/formatting. The existing pending-operation record uses localStorage plus Web Locks and retains the idempotency key across ambiguous retries. |

Baseline checks, on disposable resources only:

| Check | Result |
| --- | --- |
| `mvn -o -B -ntp verify`, in-memory H2, default CORS configuration | **Failed:** 109 tests, one failure in `MoneyManagerApplicationTests.configuredOriginCanMakeCorsRequests` (expected 200, got 403). |
| Same Maven command, H2 with the test's expected CORS origin explicitly configured | **Passed:** 109 tests, zero failures/errors/skips; build succeeded. |
| Existing V1-V7 migration test and five existing transaction/repayment concurrency tests against a separately initialized MySQL 8.0.46 instance | **Passed:** six tests. The wrapper initially exited 1 because a spawned server child survived its first cleanup; that specific child was stopped and the private data directory was removed. The existing MySQL service was not used. |
| `npm test` | **Passed:** 42 tests. |
| `npm run lint` | **Passed.** |
| `npm run build -- --outDir <temporary-directory>` | **Failed:** Windows Application Control blocked the Rollup native module. No policy bypass or dependency downgrade was attempted; the existing `dist` was not overwritten. |
| Production authentication, Postman execution, browser workflows, full MySQL suite | **Not run.** |

Documentation checks: canonical links, whitespace, Spring environment
override mappings and exact split/maximum-precision vectors passed. The
runnable example's syntax, safety guards and assertions passed against an
ephemeral in-memory stub only; its proposed application endpoints do not
exist yet and were not tested.

### Prioritized gaps

1. **P0 - configuration and credential exposure.** The committed
   `src/main/resources/application.properties` contains literal credential
   material at `app.jwt.secret` and commented literals at
   `spring.datasource.username` and `spring.datasource.password`. Its
   `spring.datasource.url` is also a literal hosted database endpoint,
   although the pre-audit README described a `DB_URL` override. Do not copy
   any values. The operator must assess and rotate anything ever used, and
   separately assess repository history; source
   cleanup is neither rotation nor history cleanup. No rotation was performed
   here. Other committed example/test material is in `.env.example` keys
   `DB_PASSWORD`, `JWT_SECRET`, `OTP_HASH_SECRET`, `SMS_API_KEY`, and
   `src/test/resources/application-test.properties` keys
   `spring.datasource.password`, `app.otp.hash-secret`, `app.jwt.secret`;
   these are not evidence of production rotation or safe production
   configuration.
2. **P0 - safe test/deployment configuration.** The actual default for
   `app.cors.allowed-origins` differed from the pre-audit README and still
   differs from the test expectation.
   `docker-compose.yml` passes `DB_URL` and `JWT_SECRET`, neither of which
   currently overrides the literal datasource URL/signing property. Its
   MySQL service also has development password fallbacks at
   `MYSQL_PASSWORD` and `MYSQL_ROOT_PASSWORD`; do not use them in production.
   Chunk 02 must externalize the datasource and signing configuration,
   reconcile the CORS contract, and prove that missing required settings fail
   safely without contacting a hosted database.
3. **P0 - ledger representation.** Current `EXPENSE` requires a money source;
   `BORROW` credits money and `LEND` debits money. None represents all
   on-behalf cases truthfully. Existing revisions and repayments guard against
   dependencies rather than maintaining corrected debt provenance.
4. **P0 - group isolation/concurrency.** There are no identity, membership,
   group financial, consent, or settlement tables. A group lock taken before
   existing user/account locks can deadlock; use Section 9's global order.
5. **P1 - reports and compatibility.** Expense-only totals, loan-only
   outstanding queries, strict frontend transaction enums, recent lists,
   account statements, and direct edit/reverse controls all require coordinated
   changes before new transaction kinds can be written.
6. **P1 - recovery and privacy.** The current single pending financial
   operation is not sufficient for new operation kinds and reconciliation
   states. A group member must never see another person's private account,
   category, reconciliation error, or financial idempotency record.
7. **P2 - charts.** Existing dashboard/report charts convert raw amounts to
   JavaScript `Number` for visual coordinates; labels use exact raw values.
   Large chart coordinates can be approximate. New financial calculations
   must not use that conversion; use server-provided bounded display ratios or
   an exact textual fallback, never chart values as financial totals.

## 2. Decisions, defaults, and scope

### User-confirmed requirements

- Groups are optional and activated from Groups. Activation atomically
  reserves a unique username and generates a unique immutable user code.
- Both targeted invitations and group invite links/codes require membership
  acceptance. A link is reusable by multiple eligible users until it expires
  or is revoked. A member deactivated by an administrator requires a new
  targeted invitation to rejoin; a still-valid link alone is insufficient.
- Groups are `SHARED_EXPENSES` or `BUSINESS_EXPENSES`. Expenses post
  immediately; only the original author may correct/reverse one, not an
  administrator. Shared expenses support selected participants, equal,
  exact-amount and percentage splits.
- Personal money-account selection is optional and private. Selecting one's
  own account authorizes only that owner's personal posting. Another user must
  explicitly accept their own import/revision and choose their own category.
- Either settlement party may propose; the counterpart confirms before a
  group balance changes. A person cannot confirm their own proposal. An
  employee may confirm a different administrator's business proposal, but
  cannot act for the business on their own reimbursement.
- Inactive members retain their own history, balances and settlement access,
  but may not initiate new expenses/corrections. Corrections append visible
  adjustments and preserve confirmed settlements. No group record is
  hard-deleted.
- An owner may restore an archived group. Before archiving a business group,
  require a different active owner/admin capable of representing the business
  for each employee with an outstanding claim or a still-compensatable receipt.
- Group balances remain in their exact group/pair; never globally simplify
  across people or groups. Business owes the employee, not other members.
  `CUSTOM` accounts stay tracking-only.

### Release defaults from the supplied plan

These are explicit scope choices, not independently confirmed requirements:

- INR only; financial dates are ISO date-only, audit timestamps UTC. One payer,
  who is the author. Existing app users only; activation is required before
  accepting membership. No guests, multi-payer, FX, interest, attachments,
  bank feeds, payroll, tax/GST accounting, budgets, or push/email/SMS delivery.
- Usernames are 3-30 ASCII letters/digits/underscore, start with a letter,
  normalize to lowercase, and are immutable for this release. User codes are
  also immutable; they are identifiers, not login credentials. No activation
  deactivation UI is provided.
- Creator is `OWNER`; there is one owner. Only the owner appoints/removes
  admins or transfers ownership, and an owner transfers before leaving.
  Admins manage regular members and invitations. Group type/currency are
  immutable; name/description are editable.
- Shared participants are active members; the payer need not participate.
  Business expenses have the business group as beneficiary, with no member
  split and no automatic employee personal expense.
- Invitations expire after seven days. New active members may read group
  history. Former members see only their own relevant history, positions and
  settlements and minimum counterpart information; they do not see unrelated
  later activity. Readmission reuses the member record.
- Archived groups are read-only for expenses and membership; history and
  settlement remain available. Settlements record payments outside the app,
  not bank transfers. No expense/group hard-delete exists.
- Keep the present visual system and responsive phone/tablet/desktop behavior.

### Additional engineering decisions for this specification

Group categories are optional, expense-only, group-owned and distinct from
private categories. Only an owner/admin manages them; inactive categories
remain in history and cannot be selected in a new expense or replacement.
Group names are not globally unique. A transfer makes the former owner an
admin. A member who voluntarily leaves may rejoin through a valid link;
readmission always restores the `MEMBER` role, not prior admin privileges.
Restoring a group does not revive revoked or expired invitations. These are
proposed defaults, not claims about existing behavior.

## 3. Financial model and exact arithmetic

Every stored financial amount is `DECIMAL(19,2)`/`BigDecimal` or an equivalent
exact integer calculation. A positive input amount is `0.01` through
`99999999999999999.99`; an individual share may be zero. Reject excess scale,
out-of-range values, non-finite/non-numeric JSON, and mismatched totals rather
than rounding input. A maximum amount is `9999999999999999999` paise, which
does **not** fit a signed 64-bit integer: use `BigInteger` for minor-unit
intermediates, not `long`. Aggregate positions/totals are computed exactly
from entries using `BigDecimal` and are not stored in a `DECIMAL(19,2)`
balance column; detect database/arithmetic overflow explicitly rather than
clamping. Existing input limits and ledger behavior remain intact.

For percentage splits accept 0-100 with at most **four** fractional digits;
the exact sum must be `100.0000`. Convert each percentage to integer
ten-thousandths of one percent, so the denominator is 1,000,000. For equal
splits use equal integer weights. Compute each exact paise quotient/remainder,
award remaining paise by descending remainder, with ties by ascending stable
**membership ID**, and return the actual awarded amounts. Exact-amount shares
must sum exactly to the expense. Participants are distinct; at least one
share is nonzero. Reject duplicate participants, an empty split, and missing
or inactive new participants. Do not perform these calculations with JS
floating point.

Examples, with membership IDs A=101, B=102, C=103:

- INR 100.00 equally among A/B/C -> 33.34, 33.33, 33.33.
- INR 0.05 at 33.3333%, 33.3333%, 33.3334% -> A 0.02, B 0.01,
  C 0.02; C has the largest remainder, A wins the remaining tie.
- A pays 1,000.00; A's share is 400.00 and B's is 600.00 -> B owes A
  600.00. If A is not a participant, A's own share is zero.

For a shared position, store a canonical pair `(lowerMembershipId,
higherMembershipId)`. A positive signed balance means the lower member owes
the higher; negative means the reverse. Net reciprocal events only for that
pair in that group. For a business position, positive means the business owes
the employee, negative means the employee owes the business. The latter can
arise from an adjustment; it never becomes a debt to another member.

Group events and owner-private entries are separate. A group expense never
posts to another member's private ledger. In a private operation, positive
PERSON movement is a receivable and negative is a payable. For expense
operations whose funding is fully represented in tracked accounts,
`MONEY delta + PERSON deltas = - own expense`; the expense is a reporting
component, not another account movement:

| Case | MONEY | PERSON | Own expense |
| --- | ---: | ---: | ---: |
| Rahul pays 1,000.00 for me | 0.00 | -1,000.00 | 1,000.00 |
| I pay 1,000.00 solely for Rahul | -1,000.00 | +1,000.00 | 0.00 |
| I pay 1,000.00, my share 400.00 | -1,000.00 | +600.00 | 400.00 |
| Rahul pays a 1,000.00 bill; my share is 400.00 | 0.00 | -400.00 | 400.00 |
| Employee pays 1,000.00 for business, with own account linked | -1,000.00 | +1,000.00 from the business | 0.00 |

Repaying a payable is MONEY `-amount`, PERSON `+amount`; collecting a
receivable is MONEY `+amount`, PERSON `-amount`. Neither is income or another
expense. Business spend is counted once in group reports, not as employee
expense or salary. A group-only expense does not change any private balance.
A separately accepted business receivable-only projection has no tracked
MONEY debit: it increases the tracked PERSON balance, is not income, and must
clearly disclose that the original funding was outside tracked accounts.

## 4. Proposed schema and migration sequence

All IDs are `BIGINT`; owner/group composite foreign keys must prevent
cross-owner and cross-group references. Financial events and revision snapshots
are append-only. Mutable heads/status/version rows are not financial history.
Use DB uniqueness and checks as well as server validation; lock before checking
state. Do not edit V1-V7. The following numbers are reserved proposals:
re-check deployed Flyway history before each chunk and use the next unused
version if another migration has already landed.

| Chunk | Migration | Contents and compatibility |
| --- | --- | --- |
| 02 | None | Configuration only; no destructive database change. |
| 03 | V8 `personal_on_behalf` | Add personal operation/revision, reporting-component, debt-origin and signed debt-event records; allow internal `ON_BEHALF` transaction kind. Add nullable effective dates for new account entries; legacy nulls retain old statement semantics. Add a versioned idempotency record format and nullable response status, expanding response storage if needed. |
| 04 | V9 `personal_debt_payments` | Add debt payment/receipt allocations and `DEBT_PAYMENT` transaction kind. Preserve existing repayments and dependency rows. |
| 06 | V10 `group_identity` | Add optional identity rows and unique normalized username/user code. No identity is generated for an existing user until they activate. |
| 06 | V11 `group_user_reference` (Java migration) | Add the unique, immutable, random opaque `group_user_ref` used to target invitations; backfill any identity activated before V11 with a fresh random value, then make it NOT NULL. |
| 08 | V12 `group_membership` | Add groups, stable memberships, membership audit, group categories, targeted invitations and hashed invite links. |
| 10 | V13 `shared_expenses` | Add group expense heads, immutable revisions/allocations, pair positions and signed financial events. |
| 11 | V14 `business_expenses` | Add business/employee position constraints and business event support; no personal posting. |
| 13 | V15 `group_expense_corrections` (implemented) | V13/V14 history tables are reused. V15 only widens the event-kind CHECK (`SHARE_ADJUSTMENT`, `CLAIM_ADJUSTMENT`), replaces the per-revision event unique key with one per (expense, revision, event type, position) and adds a revision change-kind/status/reason CHECK. V13/V14 are not rewritten. |
| 14 | V16 `group_settlements` | Add proposals, immutable receipts, source allocations and compensating proposals/receipts. (Renumbered from V15 because Chunk 13 needed V15.) |
| 16 | V17 `private_group_projection` | Add owner-private party mappings, source/revision projection heads, acceptance/audit and durable reconciliation backlog; allow internal `GROUP_EXPENSE` and `GROUP_SETTLEMENT` transaction kinds. (Renumbered from V16.) |
| 18-19 | Only if needed | Add indexes additively after measuring/reporting; no destructive down migration. |

### Relationships and constraints

- `personal_operations` has an owner, stable operation ID, kind, current
  revision/status, date, and an owner-scoped root `financial_transactions`
  reference. `personal_operation_revisions` holds before/after snapshots,
  reason, actor and UTC time. `personal_reporting_components` stores the
  expense amount/category/date for each revision; zero expense has no category.
  Debt origins and signed debt events retain the person account, source
  operation/revision and direction. An operation's account entries are
  aggregated per account and entry kind before insertion, respecting V6's
  unique entry key.
- `group_identities` has `user_id` as PK, unique lowercase username and unique
  user code. Generate the code using 128 random bits encoded as `U` plus 26
  uppercase Crockford-base32 characters; store it as a non-secret identifier.
  V11 adds a unique `group_user_ref` (`gu_` plus 26 such characters from a
  separate 128-bit draw) as the opaque invitation-target reference.
  A uniqueness collision on either value is retried in a fresh transaction. Never derive them
  from an ID or phone number.
- `groups` stores type, INR currency, name, description, active/archive state,
  metadata/membership revision and timestamps. `group_members` has a stable
  ID and unique `(group_id,user_id)`, role, active/inactive state and revision.
  The inactive head records `ADMIN_DEACTIVATED` or `VOLUNTARY` exit reason.
  A MySQL generated nullable owner guard plus a unique group/guard index
  enforces at most one active owner; the transaction enforces at least one.
  All membership/role changes append audit records. No membership is deleted.
- `group_categories` has a unique `(group_id, name_key)` including inactive
  categories, plus name, status and revision. Compute `name_key` as SHA-256
  of the UTF-8 bytes of `NFKC(strip(name)).toLowerCase(Locale.ROOT)`, matching
  the existing account-name pattern; store the stripped display name.
  Historical expense revisions retain the name as it was recorded.
- Targeted invitations reference a group and target identity, carry seven-day
  expiry and `PENDING/ACCEPTED/DECLINED/REVOKED/EXPIRED` state. Enforce at
  most one pending invitation per group/target with a generated nullable
  uniqueness guard. Expire an old pending row under lock before replacing it.
  Invite links hold a unique SHA-256 hash of a 256-bit random code, creator,
  a non-secret client request UUID unique per creator, expiry and revocation
  state, never the plaintext code.
- `group_expenses` references the author membership and group; revisions
  contain before/after values, reason and status. Allocation rows uniquely
  identify `(expense_id, revision, membership_id)` and retain exact awarded
  amounts and, where applicable, the submitted percentage. Composite FKs
  require the expense and each membership to belong to the same group.
- `group_positions` has a unique shared pair or a unique business/employee
  key and a position revision, not a mutable authoritative balance.
  `group_financial_events` records signed obligation deltas, corrections,
  reversals, confirmed settlement and compensation, each linked to its source
  revision/receipt. Event sums are authoritative.
- `group_settlements` stores the two parties, direction, amount, proposal and
  position revisions and state. A confirmation creates exactly one immutable
  receipt. Receipt allocations link to the source lots/events consumed.
  Compensation records refer to the original receipt and cannot cumulatively
  exceed it. Pending proposals never create balance events.
- `personal_group_party_mappings` is scoped to the owner, group and member or
  business entity and references an owned PERSON account. A business mapping
  refers to the group entity, never the owner's private account. Link/create
  explicitly; show any existing opening/current balance and never match by
  display name. Different parties in one group cannot silently share a
  mapping. Each `personal_group_projections` head is unique by owner and
  source kind/ID; acceptance records are unique by owner, source kind/ID and
  source revision. Backlog entries are owner-private and are never exposed
  to other members.
- A personal/group source reference, idempotency record, debt event and
  account entry must commit atomically when they describe one private posting.
  Group confirmations and other users' later private reconciliations are
  separate as specified in Section 8.

Existing LEND/BORROW rows, revisions, repayments, openings, accounts and
categories are not rewritten. A unified debt read may expose legacy loans as
`loan:<transactionId>` derived from the existing loan/repayment tables and
new direct origins as `origin:<id>` and group projection origins as
`group-origin:<id>`; do not backfill a second authoritative copy of legacy
payments. Reversed legacy loans remain history, not outstanding.
Do not manufacture usernames, group memberships, PERSON mappings, private
categories, or group records from old data. Migration tests must start from a
populated V7 database and compare balances, history, IDs and old responses.
Legacy idempotency rows keep format version zero and their existing DTO-only
response; their original envelope timestamp cannot be reconstructed. Do not
guess a status or rewrite hashes. Existing endpoints retain their controller
status and regenerate the envelope as before; new-format records store the
original complete envelope and status.
If group features were enabled before V17, backfill owner-private
reconciliation candidates from existing expense revisions, confirmed receipts
and compensations without accepting a projection or creating ledger entries.
The backfill is resumable and unique by owner/source/revision, and must not
reveal one owner's private state to another.

## 5. Personal operations and existing-module impact

Introduce internal transaction kinds `ON_BEHALF`, `DEBT_PAYMENT`,
`GROUP_EXPENSE`, and `GROUP_SETTLEMENT` in additive check-constraint
migrations. They fit the existing type column. They are server-managed:
generic `/transactions` create/update/reverse must reject them, and a
dependency links each to its owning operation/projection. Dedicated services
append compensation/replacement entries and snapshots. No new kind is a
disguised `BORROW`, `LEND`, income, or second expense.

An on-behalf operation is one atomic server transaction and has a stable
operation ID, component classification, revision, debt origins and history:

- `OTHER_PAID_FOR_ME`: take only the amount attributable to the owner, an
  owned active PERSON account for the payer and an owned active expense
  category. No money account movement. An external bill total, if known, is
  not the owner's expense or debt.
- `I_PAID_FOR_OTHERS`: take one owned active MONEY account, total paid, own
  expense amount, an expense category when own amount is positive, and
  distinct owned active PERSON accounts/amounts for the other shares.
  `ownExpenseAmount + sum(other shares) = paidAmount`. Zero own expense has
  no category and is not reported as an expense.
- A direct personal debt payment is partial or full, owner-only, and limited
  to the current signed outstanding position. A correction can create a
  reverse-direction credit after a prior payment; never clamp it or delete
  the original payment. Group-sourced debt must use group confirmation and
  owner-private reconciliation, not the direct personal payment endpoint.
- Each direct operation/person-account origin has its own stable debt
  reference and position revision. Advance that revision for every payment
  or correction affecting it; the operation revision advances only for an
  operation correction/reversal. A payment checks the debt position revision,
  not the operation revision; positions start at revision zero. If a
  correction changes the PERSON account, close the old basis with an
  adjustment and create or reuse the new account's origin; preserve payments
  and any resulting credit on the old origin.
- Legacy `loan:` debts continue through `/repayments`; their existing
  LEND/BORROW-only checks and nonnegative `OutstandingCalculator` stay
  authoritative for those loans. New signed origins use a separate
  calculator. A new endpoint cannot settle a legacy loan a second time.

`financial_transactions.amount` for these internal expense kinds represents
the operation's attributable gross amount, not necessarily own expense.
Monthly/category SQL must union the current accepted reporting component for
new kinds with legacy posted `EXPENSE`/`INCOME` rows, counting each operation
once and excluding zero expense. Debt payments and reimbursements contribute
neither income nor expense. Store a component snapshot per revision, join
only the accepted current revision for current reports, and preserve old
snapshots for audit. A date/category correction moves the current reporting
component correctly without double-counting.
Recent/detail screens must label the gross funding separately from the own
expense component; presenting the gross as the owner's expense is incorrect.
For v2 transaction and dashboard-recent responses, add owner-only
`ownExpenseAmount` and classified `components` for new kinds; preserve
existing fields and keep `amount` as the attributable gross. Debt payments
and settlements have zero own expense. A transaction's current category
filter follows its current accepted expense component, while the existing
account filter continues to include accounts from earlier entries. Record
every category ever used in `financial_transaction_categories` so the
existing category-type dependency guard also covers new operations; do not
delete historical category references on correction.

Audit and update `FinancialTransactionRepository` monthly/category/recent
queries, `DashboardService`, `ReportService`, `RepaymentService`,
`OutstandingCalculator`, `TransactionService.currentMovements`,
`ensureCorrectable`, account statements, category history, frontend enum
schemas/type labels/detail controls, and repayment screens. For new entries,
statement date is the entry's immutable effective date: a correction's
compensation uses the old posting date, and its replacement uses the new
posting date. Payment entries retain their own payment date. Audit timestamps
still show when each entry was appended. For legacy null entries retain the
existing transaction-date behavior. Preserve account
ownership, nonnegative MONEY balance, active references and `CUSTOM`
exclusion. Existing dashboard outstanding remains explicitly loan-only until
an additive generalized-debt view is introduced; do not silently relabel its
totals. PERSON dashboard totals reflect accepted private entries, which can
legitimately differ from group positions while reconciliation is pending.

## 6. Proposed API contracts

All paths below are under `/api/v1` and **do not exist yet**. Use the existing
success/error envelopes, bearer authentication, exact-origin CORS and
ownership derivation from the token. Amounts, percentages and IDs are JSON
numbers parsed losslessly by the backend and client, not quoted decimal
strings or JS `Number` calculations. Reject unknown request fields. Dates
are `YYYY-MM-DD`; timestamps are UTC. Lists use the existing
`{items,page,size,totalElements,totalPages}` shape, zero-based pages and
size 1-100. Every financial mutation below requires `Idempotency-Key`;
retries reuse the key. State-changing requests carry the indicated expected
revision. `201` means created, `200` means retrieved/updated. A new-format
idempotent replay repeats the original status and complete body, including
an original `201` and envelope timestamp; legacy replay remains as described
in Section 4.

For these proposed endpoints, return `201` for first identity activation,
new personal operations/debt payments, groups, targeted invitations, invite
links, group categories, group expenses, settlement proposals and
compensation proposals. Reads, lookups, repeated same-name activation,
corrections, reversals, membership/invitation changes, proposal transitions
and projection acceptances return `200`. Confirmations return `200` with the
new receipt ID in the acknowledgment.

### Personal payment APIs

| Method/path | Request / result |
| --- | --- |
| `POST /personal-expense-operations` | `OTHER_PAID_FOR_ME`: `{kind,attributableAmount,payerPersonAccountId,expenseCategoryId,transactionDate,description?}`. `I_PAID_FOR_OTHERS`: `{kind,paidAmount,ownExpenseAmount,moneyAccountId,expenseCategoryId?,shares:[{personAccountId,amount}],transactionDate,description?}`. Returns `PersonalOperation`. |
| `GET /personal-expense-operations/{operationId}` | Owner-only `PersonalOperation`, including classified components and debt references. |
| `GET /personal-expense-operations/{operationId}/revisions` | Owner-only before/after revision history. |
| `POST /personal-expense-operations/{operationId}/corrections` | `{expectedRevision,reason,replacement:<one creation DTO>}`; same owner/kind, append adjustment and preserve payments. |
| `POST /personal-expense-operations/{operationId}/reverse` | `{expectedRevision,reason}`; append inverse entries; preserve any paid-debt history and resulting credit. |
| `POST /personal-expense-operations/preview`, `/{operationId}/corrections/preview`, `/{operationId}/reverse/preview` | *Added in Chunk 05 as the backend-authoritative preview.* Same body/validation as the write (reason optional), no key, no writes or locks; returns `OperationPreview` with money/debt before-after effects and `sufficientFunds`. See [API.md](API.md). |
| `GET /personal-debts` | Owner-only `PersonalDebt` positions, including legacy loan references without duplicating them. |
| `POST /personal-debts/{debtRef}/payments` | For `origin:` direct-personal debt only: `{expectedRevision,amount,moneyAccountId,transactionDate,description?}`; the revision is the debt position's. Return a payment receipt, new signed position and linked transaction ID. `loan:` directs the client to `/repayments`; group origin directs it to group settlement. |

`PersonalOperation` is
`{operationId,transactionId,kind,revision,status,transactionDate,paidAmount,ownExpenseAmount,components,debts}`.
Components are `{kind:"MONEY"|"PERSON",accountId,signedAmount}` or
`{kind:"EXPENSE",categoryId,amount}`; debt references include `debtRef` and
signed outstanding. Its IDs and private accounts are visible only to the
owner. For `OTHER_PAID_FOR_ME`, returned `paidAmount` is the attributable
amount, not the other person's whole bill. Omit an `EXPENSE` component when
own expense is zero. `reason` is nonblank, trimmed, at most 500 characters.
`PersonalDebt` is `{debtRef,originKind,operationId,transactionId,
personAccountId,groupId,groupPositionId,revision,sourceRevision,direction,
amount,signedOutstanding}`; `originKind` is `DIRECT`, `GROUP`, or
`LEGACY_LOAN`, direction is `PAYABLE`, `RECEIVABLE`, or `SETTLED`, and positive
signed outstanding is a receivable. IDs not applicable to an origin are
null. Group origins identify their exact group/position and are not combined
with other groups or private debts; they reflect accepted private source
revisions and receipts, which may lag the group balance. Legacy loans have no
new position revision and use the existing repayment API.

### Identity, groups and invitations

| Method/path | Request / result |
| --- | --- |
| `GET /users/me/group-identity` | `{activated,username,userCode,groupUserRef,displayName,activatedAt}`; null identity fields when inactive. |
| `POST /users/me/group-identity` | `{username}`; atomically activate. A retry of the same normalized name returns the same identity; another name after activation is rejected. |
| `POST /group-users/lookup` | `{kind:"USERNAME"\|"USER_CODE",value}`; exact lookup of an activated user, returning only `{username,userCode,groupUserRef,displayName}`, never phone/email/ID. |
| `GET /groups`, `POST /groups` | List the caller's memberships; create with `{name,description?,type,currency:"INR"}` and `Idempotency-Key`. The caller becomes the active owner. |
| `GET /groups/{groupId}`, `PATCH /groups/{groupId}` | Read or change `{expectedRevision,name?,description?}`. Name is nonblank, max 100; description max 500. Type/currency are not editable. |
| `POST /groups/{groupId}/archive`, `/restore` | Owner supplies `{expectedRevision}`. Archive enforces the confirmed business-representative gate, disables outstanding invitations/links, and blocks expense/membership writes. Restore reopens without deleting history or reviving links. |
| `GET /groups/{groupId}/members` | Full membership list for active members only; former members receive only their own/counterpart information through permitted history/position endpoints. |
| `POST /groups/{groupId}/members/{membershipId}/role` | Owner supplies `{expectedGroupRevision,expectedMemberRevision,role:"ADMIN"\|"MEMBER"}` for an active non-owner. |
| `POST /groups/{groupId}/transfer-owner` | Owner supplies `{expectedGroupRevision,expectedMemberRevision,newOwnerMembershipId}`; target must be active. |
| `POST /groups/{groupId}/members/{membershipId}/deactivate`, `POST /groups/{groupId}/leave` | Use `{expectedGroupRevision,expectedMemberRevision}`. Admins may deactivate regular members; an owner transfers first, while admins/members may leave an active group. Never delete or forgive balances. |
| `GET /groups/{groupId}/categories`, `POST /groups/{groupId}/categories`, `PATCH /groups/{groupId}/categories/{categoryId}` | List `GroupCategory` records; owner/admin creates with `{expectedGroupRevision,name}` or changes with `{expectedGroupRevision,expectedRevision,name?,status?}`. Name is nonblank, max 100; status is `ACTIVE`/`INACTIVE`. Historical revisions retain its display snapshot. |
| `GET /groups/{groupId}/invitations`, `POST /groups/{groupId}/invitations` | Owner/admin lists or supplies `{expectedGroupRevision,target:{kind:"GROUP_USER_REF"\|"USERNAME"\|"USER_CODE",value}}` and `Idempotency-Key` to create a seven-day targeted invitation. Clients should send the `groupUserRef` obtained from lookup. |
| `GET /group-invitations`, `POST /group-invitations/{invitationId}/accept`, `/decline` | Inbox is target-only. Accept/decline uses `{expectedRevision}`; acceptance requires activation and an active group. |
| `POST /groups/{groupId}/invitations/{invitationId}/revoke` | Owner/admin supplies `{expectedGroupRevision,expectedRevision}`. |
| `POST /groups/{groupId}/invite-links` | Owner/admin supplies `{expectedGroupRevision,clientRequestId}` with a fresh UUID to create a reusable seven-day link. Return its random code once. A duplicate request ID returns `INVITE_LINK_SECRET_UNAVAILABLE`, never the code; after an ambiguous response, locate the link by request ID, revoke it, and create another. |
| `GET /groups/{groupId}/invite-links`, `POST /groups/{groupId}/invite-links/{linkId}/revoke` | Owner/admin list metadata or revoke with `{expectedGroupRevision,expectedRevision}`; rotation revokes the old link and creates a new one. |
| `POST /group-invite-links/preview`, `/accept` | Authenticated `{code}` in the request body; preview returns only name/type and expiry, acceptance is explicit membership consent. Reactivate an eligible voluntarily departed member's existing row rather than inserting another; an admin-deactivated user needs a new targeted invitation. |

`Group` is `{id,name,description,type,currency,status,revision,myMembership,createdAt,updatedAt}`;
`Membership` is `{id,userId,username,displayName,role,status,exitReason,revision,joinedAt,leftAt}`;
`exitReason` is null while active.
`GroupCategory` is `{id,groupId,name,status,revision}`.
An invitation is `{id,groupId,groupName,groupType,inviter,target,status,
revision,createdAt,expiresAt}`; `inviter`/`target` expose only username and
display name. Link metadata is `{id,creatorMembershipId,clientRequestId,
status,revision,createdAt,expiresAt}`, without its secret. The creator keeps
the non-secret request UUID in user-scoped recovery storage until an ambiguous
creation is resolved. Check that UUID before the group-revision precondition
on retry, and never store the invite secret there.
Do not expose mobile numbers, private categories, accounts or codes of other
users. Reject whitespace or other characters outside the username grammar;
normalize valid ASCII usernames to lowercase before the uniqueness check.
Invitation/link expiry is exactly 168 hours after creation in UTC. Archive may
proceed only if each nonzero business claim and each
employee with an uncompensated confirmed receipt has an active owner/admin
other than that employee; otherwise return `BUSINESS_REPRESENTATIVE_REQUIRED`.
An active member may later restore the group only if they are its owner.
Lookup uses an exact generated user code, with no ambiguous-character
substitution, and is rate-limited. Reads treat a past expiry as `EXPIRED`
without mutating data; the next locked write persists any required expiry.
Retrying an accepted targeted invitation by an active member, or accepting a
valid link while already active, returns the current membership without
another row or audit event. A used targeted invitation cannot reactivate
someone who later became inactive and returns `INVITATION_ALREADY_USED`.
A new targeted invitation can reactivate an admin-deactivated member; the
old link alone returns `READMISSION_INVITE_REQUIRED`. Readmission reuses the
membership ID and starts as `MEMBER`.

For links use `G-` plus 43 unpadded base64url characters from 32 random bytes.
Place the code in the frontend URL fragment, not a server path/query;
immediately remove it from browser history, use a no-referrer policy, send it
only in an authenticated request body, and never log it or store it in
financial recovery. Apply rate limits without changing the existing auth/CSRF
rules. No delivery provider is introduced.

### Group expenses, balances and reports

| Method/path | Request / result |
| --- | --- |
| `POST /groups/{groupId}/expenses` | `{expectedGroupRevision,amount,transactionDate,description,groupCategoryId?,split,myPersonalPosting?}`. Payer/author comes from the token; description is nonblank, max 500. `split` is required for shared groups and null for business groups. |
| `GET /groups/{groupId}/expenses`, `GET /groups/{groupId}/expenses/{expenseId}` | Group expense summaries/details under the visibility rules in Section 7. |
| `POST /groups/{groupId}/expenses/{expenseId}/corrections` | `{expectedGroupRevision,expectedRevision,reason,replacement,myPersonalPosting?}`; original active author only. Replacement uses creation's financial fields but cannot change payer, group, type or currency. |
| `POST /groups/{groupId}/expenses/{expenseId}/reverse` | `{expectedGroupRevision,expectedRevision,reason,myPersonalPosting?}`; original active author only. |
| `GET /groups/{groupId}/expenses/{expenseId}/revisions` | Before/after revisions filtered for the caller. |
| `GET /groups/{groupId}/positions`, `GET /groups/{groupId}/activity` | Backend-computed pair/business positions and append-only activity; former users receive only their own relevant items. |
| `GET /groups/{groupId}/reports/summary`, `GET /groups/{groupId}/reports/categories` | Require inclusive `fromDate`/`toDate`. Summary returns `{fromDate,toDate,currency,totalExpense,expenseCount}`; categories return `{fromDate,toDate,currency,totalExpense,items:[{groupCategoryId,categoryName,totalExpense,expenseCount}]}`. Uncategorized IDs/names are null. Settlements/reimbursements are not expenses. |

Shared `split` is `{method:"EQUAL",participants:[{membershipId}]}`
or `{method:"EXACT",participants:[{membershipId,amount}]}`
or `{method:"PERCENT",participants:[{membershipId,percentage}]}`.
`GroupExpense` returns
`{id,groupId,revision,status,visibility,authorMembershipId,author,amount,transactionDate,description,groupCategory,splitMethod,allocations,createdAt,updatedAt}`;
`author` is `{membershipId,username,displayName}`; each allocation has
`{membershipId,member:{username,displayName},amount,percentage}` with nullable
percentage. `groupCategory` is null or `{id,name}`, and `splitMethod` is null
for business. `visibility` is `FULL` or `PERSONAL_SLICE`: a former non-author
participant receives only their own allocation and payer identity, with
gross `amount`, allocation `percentage` and `splitMethod` null. Apply the
same redaction to every revision snapshot. A former author may see their own
expense and the counterpart allocations directly related to it. Group
responses never contain another owner's private
projection. `Position` returns
`{positionId,kind,revision,parties,debtor,creditor,amount}`. A party is
`{kind:"MEMBER",membershipId,username,displayName}` or
`{kind:"BUSINESS",groupId,name}`. For zero positions `debtor` and `creditor`
are null and `amount` is `0.00`; `parties` still identifies the pair/claim.
The two `parties` are ordered by membership ID for shared positions and as
business/employee for business claims. Business is never represented as a
member account.
Expense status is `POSTED`/`REVERSED`; position kind is
`SHARED_PAIR`/`BUSINESS_CLAIM`.

Creation requires active participants. A correction may adjust an inactive
person's **already historical** allocation, because it corrects that old
expense; it may not add an unrelated inactive person or create a new expense
for them. Former authors cannot correct while inactive. Any source revision
that changes an obligation basis advances the affected position revision and
invalidates its pending proposals, including when a new balance happens to
equal the old one.

### Settlement and reconciliation APIs

| Method/path | Request / result |
| --- | --- |
| `POST /groups/{groupId}/settlements` | Shared: `{positionId,expectedPositionRevision,debtorMembershipId,creditorMembershipId,amount,transactionDate,description?}`. Business: `{positionId,expectedPositionRevision,employeeMembershipId,direction:"BUSINESS_TO_EMPLOYEE"\|"EMPLOYEE_TO_BUSINESS",amount,transactionDate,description?}`. |
| `GET /groups/{groupId}/settlements`, `GET /groups/{groupId}/settlements/{settlementId}` | Caller-visible proposals and receipts. |
| `POST /groups/{groupId}/settlements/{settlementId}/confirm`, `/reject`, `/cancel` | `{expectedRevision,expectedPositionRevision}`; counterpart confirms/rejects, proposer cancels. Confirmation rechecks current direction and outstanding under lock. |
| `POST /groups/{groupId}/settlements/{settlementId}/compensations` | Either party proposes `{expectedReceiptRevision,amount,transactionDate,reason}` against a confirmed receipt. Confirm/reject/cancel the compensation through the same party/state rules. Partial compensation is permitted up to the receipt's still-uncompensated amount. |
| `GET /groups/{groupId}/settlement-compensations/{compensationId}` | Read a compensation under the party visibility rules. |
| `POST /groups/{groupId}/settlement-compensations/{compensationId}/confirm`, `/reject`, `/cancel` | Transition using `{expectedRevision,expectedReceiptRevision}`. A confirmed compensation invalidates affected pending settlement proposals. |
| `GET /users/me/group-projections` | Owner-only accepted source revisions, current group revisions and reconciliation backlog; optional `groupId`, `state`, `page`, `size`. |
| `POST /users/me/group-projections/expenses/{expenseId}/accept` | `{expectedSourceRevision,expectedProjectionRevision,mode,expenseCategoryId?,moneyAccountId?,partyMappings:[...]}`; owner explicitly accepts their own latest share/revision. `mode` is `PARTICIPANT_SHARE`, `PAYER_LINKED`, or `BUSINESS_RECEIVABLE_ONLY`. |
| `POST /users/me/group-projections/settlements/{receiptId}/accept` | `{expectedSourceRevision,expectedReceiptRevision,expectedProjectionRevision,moneyAccountId?,partyMappings:[...]}`; after explicit review, accept the receipt and all confirmed compensations at the specified head as one net posting. A zero net needs no money account. |
| `POST /users/me/group-projections/settlement-compensations/{compensationId}/accept` | `{expectedSourceRevision,expectedProjectionRevision,moneyAccountId,partyMappings:[...]}`; explicitly append the owner's inverse posting when the original receipt was already imported. |

A proposal/compensation is
`{id,positionId,revision,positionRevision,state,proposer,debtor,creditor,amount,transactionDate,receipt?}`;
state is `PENDING`, `CONFIRMED`, `REJECTED`, `CANCELLED`, or `INVALIDATED`.
`proposer` is `{membershipId,representedParty}`;
a compensation also has `originalReceiptId` and `reason`. A shared immutable
receipt is `{id,groupId,positionId,settlementId,debtor,creditor,amount,
transactionDate,confirmedByMembershipId,confirmedAt,allocations}`.
Allocations identify the source event/expense revision and exact amount,
including netting offsets. The settlement view separately reports
`compensationHead:{revision,compensatedAmount}`; this mutable head is not part
of the receipt. Receipts never contain personal account IDs.
Receipt compensation has its own revision,
references the original receipt and appends the opposite group event. Its
confirmation checks uncompensated receipt amount, not current group
outstanding, because a valid correction can create a credit.
`expectedReceiptRevision` refers to a separate compensation head, initially
zero and advanced by each confirmed compensation; the receipt itself remains
immutable, with source revision zero. Competing compensation proposals with
an older head are invalidated. For a compensation acceptance,
`expectedSourceRevision` is the confirmed compensation's revision.

For group financial writes, owner-private projection acceptances, and the
idempotent group/invitation creations, return the minimal immutable
`GroupWriteAck`:
`{operationId,resourceType,resourceId,revision,receiptId}` with a nullable
receipt ID. `resourceType` is `GROUP`, `INVITATION`, `GROUP_EXPENSE`,
`GROUP_SETTLEMENT`, `SETTLEMENT_COMPENSATION`, or `PERSONAL_GROUP_PROJECTION`;
`resourceId` identifies that head, and `receiptId` identifies the immutable
receipt created by the write, otherwise null. `operationId` identifies the
recorded write. Rich proposal, expense, group and receipt DTOs are fetched
separately under current
permissions. Thus replay after removal returns the same safe acknowledgment,
not a formerly authorized full member list or another user's private data.
Personal writes may return their owner-only `PersonalOperation`.

For all new DTOs, a `myPersonalPosting`/mapping is owner-private:
`{moneyAccountId,expenseCategoryId?,partyMappings:[{partyKind:"MEMBER"|"BUSINESS",membershipId?,personAccountId}]}`.
The business mapping has no member ID. Validate all IDs, groups, active
statuses, category type and ownership server-side. Amount zero needs no
expense category. No account IDs or private failure details are included in
another member's responses.
In an expense acceptance, `PARTICIPANT_SHARE` is for a nonpayer and forbids a
MONEY account; `PAYER_LINKED` requires the payer's own MONEY account; and
`BUSINESS_RECEIVABLE_ONLY` is for the employee, has no MONEY account or
expense category, and explicitly represents untracked original funding.
The first acceptance uses `expectedProjectionRevision:null`; subsequent
acceptances supply the current integer revision. Settlement and compensation
acceptances share the owner's projection head for that receipt. Require
exactly the mappings needed for nonzero counterpart movements. An owner-visible
reconciliation item is `{sourceKind,sourceId,acceptedSourceRevision,latestSourceRevision,
projectionRevision,state,transactionIds,pendingItems}` with state
`NOT_TRACKING`, `CURRENT`, or `REVIEW_REQUIRED`. A pending item is
`{kind,sourceId,sourceRevision,status}`, with kind `EXPENSE_REVISION`,
`SETTLEMENT`, or `COMPENSATION`, and status `AVAILABLE`, `REVIEW_REQUIRED`,
or `AWAITING_ACCOUNT`; owner-only failure details may be included.
`NOT_TRACKING` may expose available sources without asserting a private debt.
`transactionIds` contains only the owner's linked financial transactions.
Accepting a zero participant share records consent but creates no zero-amount
financial transaction and requires no category or party mapping.
An archived account may receive compensating entries reversing its historical
posting, but a new or replacement posting requires an active owned account
and an active category.

### Proposed errors

Preserve existing error codes/envelope. Add these codes with explicit statuses:

| HTTP | Codes / meaning |
| --- | --- |
| 400 | `USERNAME_INVALID`, `INVALID_GROUP_TYPE`, `INVALID_CURRENCY`, `INVALID_AMOUNT`, `INVALID_SPLIT`, `INVALID_PERCENTAGE`, `INVALID_PERSONAL_COMPONENT`, `REASON_REQUIRED` |
| 401 | Existing `UNAUTHORIZED` / `INVALID_ACCESS_TOKEN`. |
| 403 | `GROUP_IDENTITY_REQUIRED`, `GROUP_PERMISSION_DENIED`, `EXPENSE_AUTHOR_REQUIRED`, `SETTLEMENT_PARTY_REQUIRED` for an authenticated caller who may know the resource. |
| 404 | `GROUP_NOT_FOUND`, `GROUP_EXPENSE_NOT_FOUND`, `GROUP_INVITATION_NOT_FOUND`, `PERSONAL_OPERATION_NOT_FOUND`, `PERSONAL_DEBT_NOT_FOUND`; use indistinguishable not-found responses where revealing existence is unauthorized. |
| 409 | Existing `IDEMPOTENCY_PAYLOAD_MISMATCH`, `INSUFFICIENT_BALANCE`, plus `USERNAME_TAKEN`, `GROUP_IDENTITY_IMMUTABLE`, `GROUP_ARCHIVED`, `MEMBER_INACTIVE`, `MEMBER_ALREADY_ACTIVE`, `INVITATION_ALREADY_PENDING`, `INVITATION_ALREADY_USED`, `INVITE_LINK_SECRET_UNAVAILABLE`, `READMISSION_INVITE_REQUIRED`, `OWNER_TRANSFER_REQUIRED`, `BUSINESS_REPRESENTATIVE_REQUIRED`, `REVISION_CONFLICT`, `POSITION_STALE`, `SETTLEMENT_STATE_INVALID`, `SETTLEMENT_EXCEEDS_BALANCE`, `SELF_CONFIRMATION_FORBIDDEN`, `COMPENSATION_EXCEEDS_RECEIPT`, `PROJECTION_STALE`, `PROJECTION_SOURCE_REQUIRED`, `PROJECTION_ALREADY_APPLIED`, `LINKED_PROJECTION_REQUIRED`, `USE_GROUP_SETTLEMENT`, `USE_LEGACY_REPAYMENT`, `CLIENT_UPGRADE_REQUIRED`, `FEATURE_DISABLED`. |
| 410 | `INVITATION_EXPIRED`, `INVITATION_REVOKED` for a valid invitation/link presented by an eligible authenticated user. |

Validation errors identify fields without returning secrets or another user's
private identifiers. Exhausted retries/overflow are surfaced explicitly, not
silently treated as success.

## 7. Permissions and lifecycle

| Operation | Owner | Admin | Active member | Former member | Other user |
| --- | --- | --- | --- | --- | --- |
| Activate own identity / accept own invitation | Yes | Yes | Yes | Yes, for readmission to an active group | Eligible activated invitee only |
| Read full group history, members and reports | Yes | Yes | Yes, including pre-join history | No | No |
| Read own historical expenses/revisions, positions and settlement receipts | Yes | Yes | Yes | Yes, with minimum counterpart fields | No |
| Invite/revoke, manage regular members/categories | Yes | Yes | No | No | No |
| Appoint/remove admin, transfer ownership, archive/restore | Yes | No | No | No | No |
| Post expense | Yes | Yes | Yes | No | No |
| Correct/reverse expense | Only if original active author | Only if original active author | Only if original active author | No | No |
| Propose/confirm own settlement or compensation | As a party | As a party | As a party | As a party | No |
| Represent business in an employee settlement | Active, not that employee | Active, not that employee | No | No | No |
| Read/write own private projection/accounts/category | Own only | Own only | Own only | Own only | Own only |

An active owner must exist; transfer before leaving/deactivation. Deactivation
does not erase historical allocations or balances. An inactive party may
propose/confirm an existing group settlement and reconcile their own earlier
activity, but cannot post/correct an expense or participate in a new one.
Their history API filters expense revisions to those they authored or where
they appeared, returning their relevant shares and necessary counterpart
identity only. It must not expose unrelated later expenses, full member
directory, group-wide reports, or others' personal data.

An archive prevents expense creation/correction/reversal and membership,
invitation and category changes. It permits historical reads, proposals,
confirmations, compensation and private reconciliation. Pending invitations
and links are revoked on archive. The owner may restore with an expected
group revision; existing memberships and financial history are unchanged.
For business settlement a different active owner/admin is always the business
actor. A sole owner who is the claimant must appoint another admin before
confirmation; an employee can acknowledge a proposal by that other person.

## 8. Events, settlement provenance and private reconciliation

Create one signed obligation event per shared debtor/payer pair or one
business/employee event. Do not create a debt for the payer's own share.
When reconstructing a position, process immutable events by event ID;
opposite lots within that same pair/claim offset oldest-first. On confirmed
settlement, allocate the paid amount oldest-first to the remaining
same-direction lots and store immutable receipt allocations, including the
opposing source events that contributed to netting. Corrections
append differences against old/new expense revisions; offsets and
correction-created reverse lots retain source-event/revision provenance.
Never move a lot to a different pair, employee or group.

`PENDING` proposals do not reserve money and have no financial event.
Confirmation locks the position, verifies its revision and outstanding
direction/amount, appends one receipt/event and invalidates competing stale
proposals. Rejection/cancellation creates no movement. A correction or
reversal invalidates pending proposals on affected bases, but never changes
confirmed receipts. A compensation is a new two-party proposal; after
confirmation it appends the inverse receipt event. It can cross zero and
does not edit the original receipt.

For example, B owes A 600.00, a payment of 600.00 is confirmed, then the
active author corrects B's share to 400.00. The event sum is `600 - 600 + (400 - 600) =
-200` in B-owes-A orientation: A now owes B 200.00. The original receipt
stays intact, the 200.00 credit references the correction, and its later
settlement uses the same pair. In business, a reimbursed 1,000.00 claim
corrected to 600.00 yields an employee-to-business credit of 400.00.

On expense create, `myPersonalPosting` is optional. If supplied, preview the
owner's money, expense and person movements; validate all mappings/categories
and commit the group event and that owner's posting in one DB transaction.
If it fails, roll back the whole create and let the user retry or choose
group-only. Without it, post group-only. Nonpayers may later opt in without a
money movement; a business employee may separately accept a receivable-only
projection with untracked funding. If they later link the original funding,
append only the missing MONEY movement and never post the receivable again.
If the author's prior expense is already linked, every
author correction/reversal must update that author's projection atomically;
failure rolls back the group revision. Do not detach/repost or offer
group-only as a shortcut for an already-linked author. Reuse the owner's
accepted mappings/category only when they remain valid; require new owned
references when the replacement needs them, including when an old account is
archived. An author who previously kept the expense group-only may explicitly
link the current replacement during correction, posting that full current
projection exactly once.

Other members' accepted private projections are never silently rewritten.
Create durable owner-private pending revision records in the group transaction;
leave their entries untouched. Show accepted versus latest source revision.
The owner reviews the before/after and explicitly accepts a net update with
their own category/mappings. Acceptance is idempotent and append-only; if
several revisions were missed, display them, apply the net from the last
accepted revision to the latest, and mark intermediate backlog items
superseded with an audit trail.

Group settlement confirmation never depends on either party's personal
account or a private posting succeeding. Commit the receipt and durable
reconciliation state first; each human party to a shared settlement may
separately choose an owned money account and accept their side. For business
settlements only the employee may reconcile their personal side: the business
is the group entity, and the representing admin's private ledger is unaffected.
A previously tracked private debt is not marked personally settled until its
actual MONEY and PERSON movements are posted; an unlinked confirmed receipt
remains visibly pending. Before importing a monetary receipt, require the
owner to explicitly accept its contributing group debt sources, including
netting offsets, and reconcile earlier relevant receipts; otherwise return
`PROJECTION_SOURCE_REQUIRED`. This prevents a payment against an untracked
payable from falsely creating a personal receivable. Never silently import
those expenses or infer categories/mappings. Do not create a clearing MONEY
account. Failures are private and retryable; they cannot erase the confirmed
group payment. On first receipt acceptance, show all already-confirmed
compensations and atomically post their net, checking the compensation head.
Record acceptance of the receipt and every included compensation ID in that
same transaction; a unique owner/compensation constraint prevents accepting
one twice even with a different idempotency key.
If fully compensated, the owner may explicitly acknowledge the net-zero
pair without a money account, zero-amount financial transaction, or marking
the debt settled. If a receipt was already imported, each later compensation
requires an explicit, append-only inverse private posting.

## 9. Idempotency, revisions, locking and rollout gates

- Keep the existing `(user_id,key_hash)` unique namespace for **all**
  financial writes, including personal operations, group expenses,
  settlements, compensation and projection acceptance, and the new
  idempotent group/invitation creations. Keys retain the
  existing 1-128 ASCII `[A-Za-z0-9._:-]` format. Hash the key with SHA-256.
- Hash a versioned canonical typed payload including operation name, resource,
  actor, expected revisions, normalized amounts/percentages, optional
  personal posting and ordered participant/mapping IDs. Normalize amounts to
  two and percentages to four places; sort semantically unordered lists.
  Never change the canonicalizer used to replay already-recorded legacy
  requests. Store the original result and status atomically. Same key and
  payload returns the original result even after later revisions; different
  payload/operation returns conflict. Check replay before stale-revision
  rejection. Do not put invite secrets or another user's private data in
  a shared result.
- `groups.revision` advances on metadata, membership, invitation, category
  and archive/restore changes; an expense has its own revision starting at
  zero; each affected position has a revision advanced on basis changes;
  proposals, receipts' compensation totals and private projections have
  separate revisions. Check the appropriate expected values under lock.
- **Global order for every new write:** (1) pre-read IDs/revisions without
  locks; (2) lock every referenced user, including actor and all affected
  members, in ascending user ID; (3) lock group identities in ascending user
  ID; (4) lock groups in ascending group ID; (5) lock memberships in
  `(group ID, membership ID)` order; (6) lock group categories,
  expenses/revisions, positions, invitations and
  settlements/receipts in that table order and ascending ID within each;
  (7) lock personal transactions, operations, debt origins/positions/receipts,
  mappings, projection heads and backlog records in that table order and
  ascending ID within each; (8) lock private accounts in ascending ID;
  (9) lock private categories in ascending ID;
  (10) append entries/events/dependencies/idempotency results. A write that
  needs only a subsequence must never acquire an earlier class afterward.
  Existing `user -> transaction -> accounts -> category` is a subsequence.
- After locking the group, re-read membership, source and position revisions
  and the complete referenced-user set. If pre-read membership/participants
  changed, roll back and restart from the beginning with the new set; never
  acquire a newly discovered lower-order user while holding the group. Bound
  retries and return an explicit conflict. An immutable idempotency lookup
  may be done before the write transaction; check again without a new row
  lock after user locks.
  All services, including status changes and FK inserts, must obey this
  ordering; account/category-only status operations must not later acquire a
  user/group lock.
- This avoids `group -> user` versus legacy `user -> ...` cycles and the
  less-obvious case where one transaction holds group G and waits on
  participant B's user/FK lock while B holds their user lock and waits for G.
  Use `READ_COMMITTED` as in current financial writes, DB uniqueness as the
  final defense, and test deadlocks/serialization on real MySQL. Roll back
  the entire transaction before retrying a deadlock or uniqueness collision.
- Add backend feature gates for personal operations, group identity,
  membership, shared/business expenses, settlements, private projection and
  group reports, initially off. Disabled gates block new activity, but
  preserve authorized reads and the settlement, compensation and
  reconciliation writes needed to resolve existing history. Deliver an
  authenticated capabilities response for the frontend; do not enable UI
  actions until their backend and tests are ready.
- Do not enable a new posting type before the compatible reports, debt
  handling and reader/frontend are available. Until private projection is
  enabled, reject a supplied `myPersonalPosting` with `FEATURE_DISABLED`;
  never ignore the requested owner-private posting or silently downgrade it
  to group-only.
- Strict old clients cannot parse new transaction enums. Deploy compatible
  readers/frontend first and require `X-Financial-Contract: 2` on affected
  transaction/recent/statement reads (including dashboard recent and report
  account-statement) whenever the user has any new-kind transaction, even if
  it falls outside the requested page, date or filter. Add the header to
  CORS and prevent caches from mixing contract versions. Without it, return
  explicit `CLIENT_UPGRADE_REQUIRED` rather than silently omitting rows or
  mislabeling them as loans/transfers. Legacy users with no new kinds retain
  existing responses. Generic mutation
  of new kinds remains blocked. Tests must cover old open tabs and the PWA.
  Once new types are written, rollback means disabling writes and running a
  compatible reader build, not reverting to an old binary unable to read the
  new enum or deleting history.

Frontend recovery must extend the existing user/API-scoped localStorage and
Web Locks flow to every new financial kind, storing the exact canonical
payload, source/expected revisions and the same key before sending. An
ambiguous timeout remains unresolved until retry; a deterministic rejection is
only marked definitive when the server guarantees no commit. Account/secret
data must not be sent to another member, and invite-link secrets are not
financial recovery records. Invalidate affected group, projection, account,
transaction, dashboard and report queries after success or ambiguous result.

## 10. Executable acceptance fixtures for later chunks

These are **future contract tests**, not calls to the current API. Run only on
a disposable database with test users/tokens. Fixture IDs below are stable
within the test: A/B/C membership IDs 101/102/103, A's MONEY account 21,
A's PERSON-for-B account 31, A's expense category 41, shared group 71 and
business group 72. JSON numbers must be sent losslessly. The following
request/assertion fixtures are to be implemented in integration/Postman
tests; the runnable personal-operation example follows them.

1. `POST /personal-expense-operations`, key `pob-a`:
   `{"kind":"OTHER_PAID_FOR_ME","attributableAmount":1000.00,"payerPersonAccountId":31,"expenseCategoryId":41,"transactionDate":"2026-11-30"}`
   -> one operation; MONEY `0.00`, PERSON `-1000.00`, expense `1000.00`.
   Repeat the exact request/key -> same operation and no additional entries;
   change the amount with that key -> `409 IDEMPOTENCY_PAYLOAD_MISMATCH`.
2. `POST /personal-expense-operations`, key `pob-b`:
   `{"kind":"I_PAID_FOR_OTHERS","paidAmount":1000.00,"ownExpenseAmount":0.00,"moneyAccountId":21,"shares":[{"personAccountId":31,"amount":1000.00}],"transactionDate":"2026-11-30"}`
   -> MONEY `-1000.00`, PERSON `+1000.00`, expense `0.00`. Changing
   `ownExpenseAmount` to `400.00`, share to `600.00`, and adding
   `expenseCategoryId:41` with a **new** key yields `-1000.00`, `+600.00`,
   expense `400.00`. If another person paid a 1,000.00 bill but my share is
   400.00, use `OTHER_PAID_FOR_ME` with `attributableAmount:400.00` and
   assert only `-400.00` PERSON and `400.00` expense.
3. For an outstanding direct payable of 1,000.00, post
   `{"expectedRevision":0,"amount":250.00,"moneyAccountId":21,"transactionDate":"2026-11-30"}`
   to `/personal-debts/{debtRef}/payments`. Assert MONEY `-250.00`, PERSON
   `+250.00`, outstanding `750.00`, no new expense/income, and one result on
   same-key retry. Correct the original attributable expense to 200.00:
   preserve the receipt and assert the payer now owes the owner 50.00; MONEY
   remains `-250.00` and current expense is `200.00`. Overpayment and a stale
   revision must fail without entries.
4. A posts to `/groups/71/expenses`, using the fixture's current group
   revision (7 in this example, after membership setup):
   `{"expectedGroupRevision":7,"amount":1000.00,"transactionDate":"2026-11-30","description":"Meal","split":{"method":"EXACT","participants":[{"membershipId":101,"amount":400.00},{"membershipId":102,"amount":600.00}]}}`.
   Assert one expense, B owes A `600.00`, and no private ledger movements.
   B proposes 600.00 at that position revision; assert PENDING and unchanged
   position. A confirms with the proposal/position revisions; assert one
   receipt and zero position. A corrects the expense with reason and expected
   expense revision 0 to A `600.00`, B `400.00`; assert A owes B `200.00`,
   the original receipt still exists, and a correction-credit event links
   the revision. A stale proposal cannot confirm.
5. For equal 100.00 among membership IDs 101/102/103, assert allocations
   `33.34/33.33/33.33`. For 0.05 with `33.3333/33.3333/33.3334`, assert
   `0.02/0.01/0.02`. Reject `33.33333`, a percentage sum other than
   `100.0000`, or custom shares whose sum differs by even 0.01.
6. Employee E posts business expense 1,000.00 with `split:null`; assert
   business expense `1000.00`, business owes E `1000.00`, E personal expense
   `0.00`, and no other member's private entries. With E's own account and
   business mapping explicitly supplied, additionally assert E MONEY
   `-1000.00` and E PERSON receivable `+1000.00`. A different admin can
   confirm E's proposal; E cannot act as the business on their own claim.
   Conversely E may confirm a proposal made by that different admin. After a
   confirmed 1,000.00 reimbursement, correction to 600.00 makes E owe the
   business 400.00 without changing the original receipt or adding income.
7. Remove B: B can read their own relevant historical expense, position and
   receipt and can settle, but cannot post/correct or read unrelated later
   activity. A still-valid link returns `READMISSION_INVITE_REQUIRED`; a new
   targeted invitation reuses membership 102. An archived
   group disallows expense/membership writes but permits settlement; owner
   restore preserves history. The business archive gate rejects a claim or
   compensatable receipt without a distinct active representative.
8. A linked author correction either appends both group and A's private
   compensation/replacement or commits neither. B's previously accepted
   private projection stays unchanged and shows a pending revision until B
   accepts. A confirmed settlement survives a failed/missing personal MONEY
   account and remains pending for that owner; retrying acceptance posts
   exactly once. No user sees the other's account/category or private error.
9. E explicitly accepts a business receivable-only projection of 1,000.00:
   E's PERSON increases by 1,000.00, MONEY and personal expense are
   unchanged. Linking the original funding later decreases E's MONEY by
   1,000.00 without posting a second receivable. A representing admin never
   receives a personal reimbursement posting. If an expense source has not
   been accepted, importing its settlement fails with
   `PROJECTION_SOURCE_REQUIRED` until the owner explicitly accepts the source.

Also test the maximum 17-integer-digit amount, one paise, zero share, payer
excluded, duplicate membership, foreign/archived account and category,
inactive historical participant, collision/expiry/revocation, cross-user
IDOR, rollback on each entry failure, concurrent same-key retries, competing
settlements, correction versus confirmation, archive versus acceptance,
multi-user lock order, old clients, and history/report totals after
correction/compensation. MySQL concurrency/migration tests must use an
independently created disposable database/account; H2 is not evidence of
MySQL locking behavior.

### Runnable personal-operation acceptance example

After Chunks 03-05 are implemented, run this from the frontend repository
with its existing dependencies installed. Start a **local backend configured
to use an independently verified disposable database**; the loopback check
alone does not prove which database the backend uses. Create a disposable
user with an active MONEY account funded with at least 2,000.00, an active
PERSON account, and an active expense category. Set `MM_TEST_API` to its
loopback base URL ending `/api/v1/`, `MM_TEST_TOKEN` to that user's
short-lived bearer token, `MM_TEST_MONEY_ID`, `MM_TEST_PERSON_ID` and
`MM_TEST_CATEGORY_ID` to those fixture IDs, and
`MM_DISPOSABLE_CONFIRMED=yes` only after verifying the database. Do not use a
production account or paste a token into source control. The script creates
four real operations in that disposable database; it does not clean them up.
It is **not run against the current unimplemented API**.

```powershell
@'
import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import { parse, stringify, LosslessNumber } from 'lossless-json';

assert.equal(process.env.MM_DISPOSABLE_CONFIRMED, 'yes', 'Verify the disposable database first');
const api = new URL(process.env.MM_TEST_API);
assert.ok(['http:', 'https:'].includes(api.protocol));
assert.ok(['localhost', '127.0.0.1', '[::1]'].includes(api.hostname));
assert.equal(api.pathname, '/api/v1/');
assert.ok(!api.username && !api.password && !api.search && !api.hash);
const token = process.env.MM_TEST_TOKEN;
assert.ok(token, 'Set a disposable test bearer token');
const id = name => {
  const value = process.env[name];
  assert.match(value ?? '', /^[1-9]\d*$/, `Invalid ${name}`);
  return value;
};
const money = id('MM_TEST_MONEY_ID');
const person = id('MM_TEST_PERSON_ID');
const category = id('MM_TEST_CATEGORY_ID');
const n = value => new LosslessNumber(value);
const cents = value => {
  const match = /^(-?)(\d+)(?:\.(\d{1,2}))?$/.exec(String(value));
  assert.ok(match, `Invalid money value: ${value}`);
  const result = BigInt(match[2]) * 100n + BigInt((match[3] ?? '').padEnd(2, '0'));
  return match[1] ? -result : result;
};
async function request(path, body, key) {
  const headers = { Authorization: `Bearer ${token}`, 'X-Financial-Contract': '2' };
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  if (key) headers['Idempotency-Key'] = key;
  const response = await fetch(new URL(path, api), {
    method: body === undefined ? 'GET' : 'POST',
    headers, body, redirect: 'error'
  });
  return { status: response.status, body: parse(await response.text(), null, value => value) };
}
async function read(path) {
  const response = await request(path);
  assert.equal(response.status, 200);
  assert.equal(response.body.success, true);
  return response.body.data;
}
async function create(payload, key = randomUUID()) {
  const response = await request('personal-expense-operations', stringify(payload), key);
  assert.equal(response.status, 201);
  assert.equal(response.body.success, true);
  return response;
}
function component(operation, kind, expectedId, amount) {
  const found = operation.components.filter(item => item.kind === kind);
  if (amount === null) return assert.equal(found.length, 0);
  assert.equal(found.length, 1);
  const item = found[0];
  assert.equal(item[kind === 'EXPENSE' ? 'categoryId' : 'accountId'], expectedId);
  assert.equal(cents(kind === 'EXPENSE' ? item.amount : item.signedAmount), amount);
}
const report = 'reports/monthly-summary?year=2026&month=11';
const beforeMoney = cents((await read(`accounts/${money}/balance`)).balance);
const beforePerson = cents((await read(`accounts/${person}/balance`)).balance);
const beforeExpense = cents((await read(report)).totalExpenses);
assert.ok(beforeMoney >= 200000n, 'Fund the disposable MONEY account first');
const date = '2026-11-30';
const other = amount => ({
  kind: 'OTHER_PAID_FOR_ME', attributableAmount: n(amount),
  payerPersonAccountId: n(person), expenseCategoryId: n(category), transactionDate: date
});
const paid = (own, share) => ({
  kind: 'I_PAID_FOR_OTHERS', paidAmount: n('1000.00'), ownExpenseAmount: n(own),
  moneyAccountId: n(money), ...(own === '0.00' ? {} : { expenseCategoryId: n(category) }),
  shares: [{ personAccountId: n(person), amount: n(share) }], transactionDate: date
});
const key = randomUUID();
const first = await create(other('1000.00'), key);
const replay = await create(other('1000.00'), key);
assert.deepEqual(replay, first);
const conflict = await request('personal-expense-operations', stringify(other('1001.00')), key);
assert.equal(conflict.status, 409);
assert.equal(conflict.body.errorCode, 'IDEMPOTENCY_PAYLOAD_MISMATCH');
component(first.body.data, 'MONEY', money, null);
component(first.body.data, 'PERSON', person, -100000n);
component(first.body.data, 'EXPENSE', category, 100000n);
const mixed = (await create(paid('400.00', '600.00'))).body.data;
component(mixed, 'MONEY', money, -100000n);
component(mixed, 'PERSON', person, 60000n);
component(mixed, 'EXPENSE', category, 40000n);
const entirelyOthers = (await create(paid('0.00', '1000.00'))).body.data;
component(entirelyOthers, 'MONEY', money, -100000n);
component(entirelyOthers, 'PERSON', person, 100000n);
component(entirelyOthers, 'EXPENSE', category, null);
const partial = (await create(other('400.00'))).body.data;
component(partial, 'MONEY', money, null);
component(partial, 'PERSON', person, -40000n);
component(partial, 'EXPENSE', category, 40000n);
assert.equal(cents((await read(`accounts/${money}/balance`)).balance) - beforeMoney, -200000n);
assert.equal(cents((await read(`accounts/${person}/balance`)).balance) - beforePerson, 20000n);
assert.equal(cents((await read(report)).totalExpenses) - beforeExpense, 180000n);
console.log('Disposable personal-operation acceptance passed');
'@ | node --input-type=module -
```

## 11. Remaining delivery chunks and touched modules

The supplied delivery order is authoritative; paths below identify expected
touchpoints, not permission to implement multiple chunks at once. Each chunk
updates its own API/Postman/README contracts and focused tests, runs the
applicable backend/frontend checks, and hands off before the next.

| Chunk | Scope and expected modules |
| --- | --- |
| 02 | Backend `application.properties`, `config`, security/secret configuration, `.env.example`, Docker configuration, README/API and configuration tests; operator rotation is separate. |
| 03 | Backend `transaction`, `account`, new personal-operation/debt entities/services/controllers, V8, financial idempotency/dependency helpers, API/Postman and posting/migration tests. |
| 04 | Backend personal debt payments/corrections, `repayment`, `transaction`, `report`, `dashboard`, V9, API/Postman and debt/report/concurrency tests. |
| 05 | Frontend `features/transactions`, `features/repayments`, `api`, schemas, exact currency/recovery utilities, query invalidation, navigation as needed, tests and README. |
| 06 | Backend `user`, security authorization, group identity API, V10, API/Postman and identity/uniqueness tests. |
| 07 | Frontend Groups navigation/route, activation/profile components, `api`, schemas, session handling, tests and README; existing visual system. |
| 08 | Backend group/membership/invitation/category entities, controllers/services/repositories, V12, lock helpers, API/Postman and lifecycle/privacy/MySQL tests. |
| 09 | Frontend Groups membership, invitations/link acceptance, lifecycle/roles, routes, API/query state, responsive tests and README. |
| 10 | Backend shared expenses, split allocator, pair events/positions, V13, idempotency/revisions, API/Postman and exactness/MySQL tests. |
| 11 | Backend business claims/events/reports and representative permissions, V14, API/Postman and business isolation tests. |
| 12 | Frontend shared/business expense forms, group detail/activity, lossless API/schema helpers, preview/query invalidation, tests and README. |
| 13 | Backend expense revisions/reversal/history, author/inactive/archive guards, group event provenance, V15 and API/Postman/tests; corresponding frontend history/correction controls. |
| 14 | Backend proposals, receipts, allocations, invalidation and compensation, V16, API/Postman plus concurrency/authorization tests. |
| 15 | Frontend settlement/proposal/compensation screens and recovery, lossless clients, query invalidation, tests and README. |
| 16 | Backend private mappings, projection/revision acceptance and durable settlement backlog, V17, transaction/report integration, API/Postman plus atomicity/privacy tests. |
| 17 | Frontend opt-in preview, owner mappings/categories, reconciliation/backlog and recovery, API/schemas, tests and README. |
| 18 | Backend group reports and personal dashboard/report queries; frontend reports/dashboard/charts, exact display and invalidation; API/Postman, tests and README. |
| 19 | Both repositories: full regression, populated-database migration, real-MySQL lock/race/idempotency tests, privacy/old-client/PWA tests and responsive browser verification. |
| 20 | Future staged release only: additive compatible backend, gates off, frontend, staging verification, then enable; operator-managed credential rotation and compatible read-only rollback. **Not performed in Chunk 01.** |

### Chunk 02 handoff

Resolve the P0 configuration/credential findings first. Remove literal
credential material from current source without quoting it, require correctly
scoped environment settings, honor documented database configuration, align
the CORS test/default contract, and add tests proving no accidental hosted
database connection. Ask the operator to rotate any previously used
credentials and assess history; do not claim that source edits rotate them.
Do not implement payments or groups in that chunk.

### Chunk 03 handoff

Implemented (backend only; the feature flag `FEATURE_PERSONAL_OPERATIONS` defaults to `false`):

- **Migration `V8__personal_on_behalf.sql`** (additive). Earlier migrations are unchanged.
  - Adds `ON_BEHALF` to `chk_transaction_type`.
  - Adds nullable `account_entries.effective_date`, which is set for new operation entries only. Legacy rows stay `NULL`.
  - Adds `format_version`, `operation_name` and `response_status` to `financial_write_requests`. Legacy rows default to format `0`; `chk_write_request_format` enforces the allowed combinations.
  - Adds the tables `personal_operations` (one per transaction), `personal_operation_revisions` (unique `(operation_id, revision)`), `personal_reporting_components` (unique `(operation_id, revision)`), `personal_debt_origins` (unique `(operation_id, person_account_id)`) and `personal_debt_events` (unique `(origin_id, position_revision)`).
  - Every table uses composite `(id, user_id)` owner foreign keys.
- **Posting.** One `ON_BEHALF` transaction per operation, with `amount = paidAmount`.
  - `OTHER_PAID_FOR_ME`: one PERSON entry of `-attributable`. There is no MONEY entry and no insufficient-funds check.
  - `I_PAID_FOR_OTHERS`: a MONEY entry of `-paid` (insufficient-funds policy applies) and one PERSON entry of `+share` per share.
  - An own expense greater than 0 becomes a `personal_reporting_components` row. Monthly/category reports and dashboard monthly totals add only these rows, so an `ON_BEHALF` amount is never counted as income or as a second expense.
  - Each PERSON share also gets a debt origin and an `ORIGIN` debt event. Their `signed_amount` equals the PERSON entry, so a positive amount is a receivable.
  - The dependency `PERSONAL_OPERATION` is recorded, and the category history row is written.
- **Locking.** The user row is locked first. Then accounts are locked in ascending ID order, then the category. The transaction is `READ_COMMITTED`.
- **Idempotency.**
  - The fingerprint is a SHA-256 hash of the canonical payload `personal-expense-operation.create.v1`, with shares sorted by person account ID.
  - The full response envelope and status are stored under operation name `PERSONAL_EXPENSE_OPERATION_CREATE`.
  - Replays are byte-identical. A different payload or operation, or a legacy-format key, returns `409 IDEMPOTENCY_PAYLOAD_MISMATCH`.
- **API and DTOs.** Implemented exactly as listed in [API.md](API.md).
  - The response is a superset of the proposed `PersonalOperation` above: it adds `description`, `createdAt` and `updatedAt`.
  - Components use one shape, `{kind, accountId, categoryId, signedAmount, amount, debtRef}`, with null fields omitted.
  - Debts are `{debtRef:"origin:<id>", personAccountId, originDirection, direction, signedOutstanding, revision}`.
  - Error codes added: `INVALID_AMOUNT`, `INVALID_SPLIT`, `INVALID_PERSONAL_COMPONENT`, `PERSONAL_OPERATION_NOT_FOUND`, `FEATURE_DISABLED` and `CLIENT_UPGRADE_REQUIRED`.
- **Existing modules.**
  - `/transactions` rejects `ON_BEHALF` creates and updates, and blocks corrections and reversals of `ON_BEHALF` rows.
  - Repayments still accept LEND/BORROW originals only.
  - The transaction get/list/recent and report account-statement reads return `409 CLIENT_UPGRADE_REQUIRED` without `X-Financial-Contract: 2` once the user owns `ON_BEHALF` rows. Dashboard recent returns that `409` only when its ten returned rows include one, which keeps that endpoint's query budget. With the header, these reads include `operationId`, `ownExpenseAmount` and `components` for those rows.
  - `/accounts/{id}/statement` exposes no transaction types and is not gated.
  - CORS allows the new header, and `/api/v1/` responses send `Vary: X-Financial-Contract`.

### Chunk 04 contracts (inputs; implemented as recorded in the Chunk 04 handoff)

- **Debt payments.** `POST /personal-debts/{debtRef}/payments` and `GET /personal-debts` follow §6.
  - Add migration `V9`, which re-creates `chk_personal_debt_event_kind` to include `PAYMENT`.
  - A payment locks the user, then the origin row, then the accounts in ascending ID, following the §9 order
    (class 7 before class 8). *Corrected in Chunk 04: an earlier draft of this line said "after the accounts",
    which contradicted §9.*
  - It appends a `PAYMENT` event with the next `position_revision` and creates a linked transaction. Debt payments must not use `REPAYMENT_*` against `ON_BEHALF` rows: that path is intentionally rejected today.
  - The outstanding amount is the sum of `personal_debt_events.signed_amount`.
- **Corrections and reversal.** Both require `expectedRevision`. Each appends a `personal_operation_revisions` row (CHECK already allows `CORRECTION`/`REVERSAL` with `before_snapshot` and `reason`).
  - Append a new `personal_reporting_components` row per revision. Reports must then read only the latest revision per operation; today exactly one revision (0) exists.
  - Post inverse/adjusting `account_entries` with the existing entry kinds `CORRECTION_REVERSAL`, `CORRECTION_POST` and `REVERSAL`.
  - Append `CORRECTION_ADJUSTMENT`/`REVERSAL_ADJUSTMENT` debt events that preserve confirmed payments. A resulting credit stays as a negative outstanding amount.
- **Reports.** Statement and report date filtering should move to `account_entries.effective_date`, falling back to the transaction date for legacy entries.
  - Loan-only outstanding totals (`/repayments/outstanding`, `/dashboard/outstanding`, `/reports/lending-borrowing`) currently exclude personal debt origins and must incorporate them without double-counting legacy loans.
- **Frontend (Chunk 05).** The frontend must send `X-Financial-Contract: 2` on all authenticated requests and use `GET /capabilities` before showing the form.
  - Send amounts as exact JSON numbers, never computed in floating point.
  - Reuse the same `Idempotency-Key` on a retry of the same payload.

### Chunk 04 handoff

Implemented (backend only). Personal-debt payments and operation reversal work regardless of
`FEATURE_PERSONAL_OPERATIONS`; operation corrections require it, like creation.

- **Migration `V9__personal_debt_payments.sql`** (additive; V1–V8 unchanged).
  - Re-creates `chk_transaction_type` with `DEBT_PAYMENT` and `chk_personal_debt_event_kind` with `PAYMENT`.
  - Adds `uk_personal_debt_event_id_user (id, user_id)` so payments can reference events with an owner FK.
  - Creates `personal_debt_payments`: owner FKs to origin, event, transaction and money account; unique
    `transaction_id` and `event_id`; CHECKs `direction IN ('RECEIVED','MADE')`, `amount > 0`,
    `position_revision > 0`. No historical backfill is needed: legacy loans keep their repayment tables, and
    V8 rows already carry `ORIGIN` events.
- **Debt payments** (`POST /personal-debts/origin:<id>/payments`, schema `personal-debt-payment.create.v1`,
  operation `PERSONAL_DEBT_PAYMENT_CREATE`, `201`).
  - Order: key format → ref parse (`loan:` / `group-origin:` redirect) → body validation → fingerprint →
    user lock → replay → origin lock → `expectedRevision` = origin `position_revision` → outstanding check
    (no overpayment, no payment of a settled debt) → accounts locked in ascending ID → MONEY must be active
    and owned; insufficient funds only for `MADE`.
  - Posts one `DEBT_PAYMENT` transaction (no category; source = MONEY for `MADE`, destination = MONEY for
    `RECEIVED`; person set) with `POST` entries dated at the payment date, one `PAYMENT` debt event whose
    signed amount equals the PERSON entry, the payment row, and the dependency `PERSONAL_DEBT_PAYMENT`.
    Bumps the origin `position_revision`. A payment is never income or expense.
- **Correction** (`POST /personal-expense-operations/{id}/corrections`, schema
  `personal-expense-operation.correct.v1`, operation `PERSONAL_EXPENSE_OPERATION_CORRECT`, `200`).
  - Lock order: user → financial transaction → operation → debt origins (ascending ID) → old ∪ new
    accounts (ascending ID) → category. Same kind only; full creation validation of the replacement;
    insufficient funds on the **net** MONEY change.
  - Appends `CORRECTION_REVERSAL` (old movements, old date) and `CORRECTION_POST` (new movements, new date)
    entries at revision N+1, a reporting component at N+1 when own expense > 0, and per person
    `CORRECTION_ADJUSTMENT = new basis − current basis` (basis = sum of non-`PAYMENT` events). A new person gets
    a new origin; a removed person's basis goes to 0. Payments are untouched, so credits appear naturally:
    600 receivable fully paid then corrected to 400 → outstanding −200; spec example 3 (payable −1,000, 250
    paid, corrected to 200) → +50.
  - Revision row `CORRECTION` with before/after snapshots and the reason.
- **Reversal** (`POST /personal-expense-operations/{id}/reverse`, schema `personal-expense-operation.reverse.v1`,
  operation `PERSONAL_EXPENSE_OPERATION_REVERSE`, `200`). Same lock order (no category). `REVERSAL` entries of
  the current movements, `REVERSAL_ADJUSTMENT = −basis` per debt, status `REVERSED` on operation and
  transaction, revision row `REVERSAL`. Archived accounts are allowed (legacy parity). A paid debt becomes a
  credit, e.g. 1,000 payable with 600 paid then reversed → +600 receivable, settled with a `RECEIVED` payment.
- **Read models.**
  - `GET /personal-debts` merges `DIRECT` origins and legacy loans (`loan:<txId>`); `GROUP` is reserved.
    `PersonalDebt` is the §6 shape plus `personAccountName` and `transactionDate`; `sourceRevision` is the
    operation revision; `revision` is null for loans. Detail adds the event history with `paymentId`.
  - Transaction get/list/recent and dashboard recent classify `DEBT_PAYMENT` rows (MONEY + PERSON components,
    PERSON with `debtRef`, own expense 0). The contract gate covers `DEBT_PAYMENT` (it cannot exist without
    an `ON_BEHALF` row, so the per-user probe is unchanged).
  - Reports use the reporting component at the operation's current revision and only `POSTED` operations,
    so a correction moves expense date/category and a reversal removes it — counted once.
  - Statements (`/reports/account-statement`, opening balances, period sums) use
    `coalesce(entry.effective_date, transaction.transaction_date)`, so correction-reversal entries keep the old
    date and replacement entries carry the new date; legacy entries are unchanged.
  - `/dashboard/outstanding` and `/reports/lending-borrowing` keep their loan-only fields and add
    `directPersonalReceivable`, `directPersonalPayable`, `combinedReceivable`, `combinedPayable`.
    `/repayments/outstanding` stays loan-only (its rows and statuses are loan-specific); clients needing all
    debts use `/personal-debts`. Dashboard summary receivable/payable already came from PERSON balances and
    therefore include direct debts exactly once.
- **Legacy guards kept.** `/transactions` rejects creating/updating `DEBT_PAYMENT` (`400 INVALID_TRANSACTION_TYPE`)
  and blocks correcting/reversing `ON_BEHALF`/`DEBT_PAYMENT` rows (`409 TRANSACTION_HAS_DEPENDENCIES`);
  `/repayments` still accepts LEND/BORROW originals only. No correction guard was relaxed for other types.
- **Errors added:** `PERSONAL_DEBT_NOT_FOUND` (404), `REVISION_CONFLICT` (409), `USE_LEGACY_REPAYMENT` (409),
  `USE_GROUP_SETTLEMENT` (409). Capabilities adds `personalDebtPayments: true`.
- **Known limitations.** Debt payments themselves cannot be corrected or reversed (a mistaken payment is
  offset with an opposite payment only once the sign allows it); no interest or schedules; `GROUP` origins
  return nothing until group chunks; list pagination is in memory over the user's debts (bounded by size
  ≤ 100 per page, acceptable for personal volumes).

### Chunk 05 contracts (frontend inputs)

- Gate UI on `GET /capabilities`: create/correct operation forms only when `personalExpenseOperations` is true;
  debt list/payment and reverse when `personalDebtPayments` is true.
- Send `X-Financial-Contract: 2` on every authenticated request; render `ON_BEHALF` and `DEBT_PAYMENT` rows from
  backend `components` (never derive amounts client-side) and never label them as LEND/BORROW/REPAYMENT.
- Debts screen: `GET /personal-debts` (filters `personAccountId`, `status`, `originKind`), detail
  `GET /personal-debts/{debtRef}`; `debtRef` must be URL-path-safe as returned (`origin:<id>`, `loan:<id>`).
  For `loan:` refs route to the existing repayment form; for `origin:` refs use the payment form with
  `expectedRevision = debt.revision`. Show `signedOutstanding` sign as "owes you" / "you owe"; never assume the
  original direction persists after corrections.
- Correction form: prefill from `GET /personal-expense-operations/{id}`, send
  `{expectedRevision: operation.revision, reason, replacement}` with the same `kind`; reverse sends
  `{expectedRevision, reason}`. On `409 REVISION_CONFLICT` reload and ask the user to re-confirm.
- Persist each write's canonical body, idempotency key and expected revision in the existing recovery store
  before sending; retry with the same key and body; treat `409 IDEMPOTENCY_PAYLOAD_MISMATCH` as a client bug.
- After success or an ambiguous result invalidate: operation detail/revisions, personal debts, transactions,
  accounts/balances, dashboard (summary, recent, outstanding, monthly) and reports.
- Amounts: exact JSON numbers with at most two decimals; display from strings returned by the backend using
  the existing lossless helpers.
- **Preview (backend dependency resolved in Chunk 05).** Chunk 04 shipped no preview endpoint, but Chunk 05
  requires a backend-authoritative preview of expense, money and debt effects. Chunk 05 therefore added the
  read-only `POST /personal-expense-operations/preview`, `/{id}/corrections/preview` and `/{id}/reverse/preview`
  endpoints (no migration, no writes, capability `personalOperationPreview`). The frontend displays only these
  server results as effects; client arithmetic is limited to exact split-balance validation and "fill remaining".
  A reversed operation's `components` array is empty (documented in API.md).

### Chunk 06 handoff (implemented: optional Groups activation and public identity)

- **Migration `V10__group_identity.sql` (additive).** `group_identities(user_id PK/FK users, username
  VARCHAR(30) UNIQUE, user_code CHAR(27) UNIQUE, activated_at)` with case-sensitive CHECKs
  (`^[a-z][a-z0-9_]{2,29}$`, `^U[0-9A-HJKMNP-TV-Z]{26}$`) and `group_identity_rate_limits(user_id, scope
  ACTIVATION|LOOKUP, window_started_at, request_count)`. No backfill: every existing user starts inactive.
  Registration, login, `users/me` and all personal financial endpoints are unchanged.
- **Migration `db.migration.V11__group_user_reference` (additive Java migration).** Adds
  `group_identities.group_user_ref CHAR(29)` (`uk_group_identity_user_ref` UNIQUE, CHECK
  `^gu_[0-9A-HJKMNP-TV-Z]{26}$`). Java because MySQL and H2 share no portable random SQL function: rows activated
  before V11 receive a fresh SecureRandom reference, then the column becomes NOT NULL. It is self-contained and
  never calls application code.
- **APIs (see API.md "Groups identity").** `GET /users/me/group-identity` (always available; inactive returns
  `{activated:false}`), `POST /users/me/group-identity` `{username}` with optional `Idempotency-Key`
  (201 first activation, 200 same-name retry, keyed replay returns the stored response), and
  `POST /group-users/lookup` `{kind: USERNAME|USER_CODE, value}` returning exactly
  `{username, userCode, groupUserRef, displayName}`. `groupUserRef` is the stable opaque reference for invitation
  targets (also in the caller's own identity); it is not a lookup key, credential, session or invitation token. No
  numeric IDs, mobile, activation time, accounts, balances or tokens are returned to other users.
- **Rules.** Username trimmed and lowercased, 3–30 ASCII letters/digits/underscore starting with a letter, reserved
  names rejected; username, code and reference immutable (`409 GROUP_IDENTITY_IMMUTABLE` for a new name). Code =
  `U` + 26 Crockford base32 characters and reference = `gu_` + 26 such characters, each from its own 128
  `SecureRandom` bits. Activation runs in one transaction (lock user row, then `group_identities`); unique-key
  collisions on the code or reference are retried with new values up to 5 times in fresh transactions, then
  `503 GROUP_IDENTITY_UNAVAILABLE`; a username race yields `409 USERNAME_TAKEN` for all but one caller.
- **Privacy/rate limits.** Exact match only (no search, prefix or listing); every miss is the same
  `404 GROUP_USER_NOT_FOUND`; caller must be activated (`403 GROUP_IDENTITY_REQUIRED`). DB-backed per-user fixed
  windows in their own committed transaction: activation attempts by not-yet-activated users (default 10/h) and
  all lookups (default 20/min) → `429 GROUP_IDENTITY_RATE_LIMITED`.
- **Gate.** `app.features.group-identity` (`FEATURE_GROUP_IDENTITY`, default `false`): activation and lookup return
  `409 FEATURE_DISABLED` (checked before idempotent replay). Capabilities adds `groupIdentity` and
  `groupFinancials` (always `false` until group finance chunks pass their gates).
- **Limitations.** 429 carries no `Retry-After` header; `displayName` becomes visible to exact lookups once a user
  activates (documented in API.md); no frontend UI yet; credential rotation remains an external operator action.

### Chunk 07 contracts (inputs)

- Require an activated identity for every group/invitation write (`403 GROUP_IDENTITY_REQUIRED`); gate group
  endpoints with a separate flag and keep `groupFinancials=false` until its chunk.
- Targeted invitations take `{kind: GROUP_USER_REF|USERNAME|USER_CODE, value}`; `GROUP_USER_REF` (the
  `groupUserRef` returned by lookup) is the preferred, stable target. All kinds use exact matching and the same
  indistinguishable not-found behaviour, and count against the lookup rate limit; store the invitee `user_id`
  server-side, never expose it. Add `GroupIdentityRepository.findByGroupUserRef` in that chunk.
- Next migration number is `V12` (`group_membership`); later planned versions are shifted by one (see §4).
- Lock order: user row → `group_identities` → group → membership/invitation rows (extends §9; never lock a group
  before the user rows involved).

### Chunk 08 handoff (implemented: groups, membership, invitations and lifecycle)

- **Migration.** `V12__group_membership.sql`: `expense_groups` (named to avoid the MySQL reserved word `groups`),
  `group_memberships` (unique `(group_id,user_id)`; a CHECK-constrained nullable `owner_guard` with a unique index so at most
  one `OWNER` per group), `group_categories` (unique `(group_id,name_key)`), `group_invitations` (CHECK-constrained
  pending-guard unique index: one pending invitation per group/target), `group_invite_links` (unique `code_hash`,
  unique `(creator_membership_id,client_request_id)`; the code itself is never stored), append-only `group_audit_events`;
  CHECKs on enums and `expires_at > created_at`; rate-limit scope CHECK re-created to add `INVITE_LINK`. No backfill.
- **API.** Documented exactly in API.md "Groups membership" (groups, members/roles, transfer, leave/remove,
  archive/restore, activity, categories, targeted invitations, invite links, permissions table). Capabilities adds
  `groupMembership` (appended last; additive).
- **Gate.** `FEATURE_GROUP_MEMBERSHIP` (default `false`) AND `FEATURE_GROUP_IDENTITY`; writes, link preview and
  link accept return `409 FEATURE_DISABLED` when off; reads remain available. `groupFinancials` stays `false`.
- **Locking.** Users ascending → group row → memberships ascending → caller membership → invitation/link row;
  idempotent replay runs after the user lock. Lock timeouts/deadlocks retry up to three times then
  `409 GROUP_WRITE_CONFLICT`; uniqueness races map to the same code. Every write bumps `expense_groups.revision`
  and audit rows record the post-bump revision.
- **Privacy.** Responses carry `username`/`displayName` and membership IDs only; no user IDs, mobile numbers,
  accounts or balances. Outsiders get `404 GROUP_NOT_FOUND`; foreign or guessed sub-resource IDs get 404s scoped to
  the group. Former members read only the group summary, their own membership and activity about themselves.
- **Deviations from §6/§7 proposals.** Removal is `POST …/members/{id}/remove` (not `/deactivate`); link rotation is
  `POST …/invite-links/{id}/rotate`; category status is `ACTIVE|INACTIVE`; invite-link creation uses a
  `clientRequestId` instead of `Idempotency-Key` because the secret is never replayed (reuse →
  `409 INVITE_LINK_SECRET_UNAVAILABLE`); the business-representative archive rule is deferred to Chunk 11 because
  no business claims exist yet.
- **Tests.** `GroupMembershipTests` (lifecycle, roles, guessed/mismatched IDs, invitations, links, archive,
  concurrent link joins, concurrent same-user accepts, concurrent invitations to one target), `GroupMembershipMigrationTests`, updated identity/capability tests.
- **Limitations.** No live Postman run; no dedicated test for the `INVITE_LINK` 429 path (shared limiter is
  covered by identity tests); 429 has no `Retry-After`; no notifications (in-app inbox only).

### Chunk 09 contracts (frontend inputs)

- Show group creation, lists and lifecycle only when `capabilities.groupMembership` is true; keep all financial
  actions hidden (`groupFinancials=false`).
- Send `Idempotency-Key` on `POST /groups` and `POST /groups/{id}/invitations` and reuse it on retry. Generate a
  fresh `clientRequestId` per invite-link creation/rotation; show the returned `code` once with a copy action and
  never persist it; on `INVITE_LINK_SECRET_UNAVAILABLE` offer revoke-and-recreate.
- Always send the latest `revision`/`groupRevision`/member `revision`; on `REVISION_CONFLICT` or
  `GROUP_WRITE_CONFLICT` refetch and let the user retry.
- Invite links are entered/pasted as codes and sent in request bodies (preview, then explicit accept). Users without
  an activated identity get `403 GROUP_IDENTITY_REQUIRED` and should be routed to activation, then resume.
- Map `READMISSION_INVITE_REQUIRED`, `OWNER_TRANSFER_REQUIRED`, `GROUP_ARCHIVED`, `INVITATION_EXPIRED`,
  `INVITATION_REVOKED`, `INVITATION_ALREADY_USED`, `INVITATION_ALREADY_PENDING`, `MEMBER_ALREADY_ACTIVE`,
  `GROUP_CATEGORY_NAME_TAKEN` and `GROUP_IDENTITY_RATE_LIMITED` to explicit messages.

### Chunk 09 handoff (implemented in the frontend: groups, invitations and membership UI)

- **Scope.** This was a frontend-only chunk; the backend and its migrations are unchanged.
  - Routes: `/groups` (paginated list, invitation inbox, join with a code, create dialog), `/groups/join` (preview,
    then explicit accept) and `/groups/:groupId` (active view or restricted former-member view).
  - Every Chunk 08 endpoint is used, except group PATCH and group categories, which are deferred.
  - Strict response schemas are in `src/api/groupMembership.api.js`.
- **Invite secrecy.** Links use the form `/groups/join#code=…`.
  - The fragment is moved to per-tab `sessionStorage` with a 1-hour expiry and stripped from the URL.
  - The code is sent only in POST bodies and kept out of query keys, logs and URLs.
  - It survives login, registration and activation; return paths are internal only.
- **Idempotency.**
  - Create and targeted invite keep their key and body in `localStorage`, serialised with Web Locks, and reuse them
    after uncertain results.
  - Each link create or rotate sends a fresh `clientRequestId`.
  - Stale and archived errors trigger a refetch.
- **Mapped errors.** All Chunk 09 contract codes are mapped except `GROUP_CATEGORY_NAME_TAKEN`, which can't occur
  because there is no categories UI.
- **Checks.**
  - `npm test`: 67/67 passed.
  - `npm run lint`: 0 problems.
  - `npm run build`: succeeded.
  - Disposable end-to-end run against MySQL 8.0, the V1–V12 backend and the Vite dev server:
    - deep link while signed out, then login, then activation, then preview and join, on mobile;
    - exact username and code lookup, duplicate-invite error, inbox accept;
    - admin appointment, admin limited to ordinary members, removal, restricted view;
    - removed-member link refusal, then readmission by direct invitation (`MEMBER_REJOINED`);
    - stale revision conflict, archive copy, ownership transfer, owner-can't-leave note, leave, guessed IDs.
- **Chunk 10 inputs.**
  - Replace `ExpensesPlaceholder` only once `groupFinancials` is true.
  - Reuse `permissions`, `useGroupAction`, `keyedWrite` and the former-member view for financial history access.

### Chunk 10 handoff (implemented: shared expenses, exact splits and group ledger backend)

- **Migration `V13__shared_expenses.sql`** (additive; no backfill):
  - `group_expenses`: current state, with `status` POSTED/REVERSED and `revision`.
  - `group_expense_revisions`: append-only; the `operationId` of the write acknowledgment.
  - `group_expense_allocations`: one row per participant; zero allocations are allowed and unique per expense/member.
  - `group_positions`: one `SHARED_PAIR` per ordered member pair (`lower < higher`, unique per group).
  - `group_financial_events`: append-only `SHARE_OBLIGATION` rows with expense, revision and allocation provenance.
    A position's balance is the signed sum of its events; lower→higher is positive.
- **API.** Endpoints under `/api/v1/groups/{groupId}`, exactly as documented in API.md "Group shared expenses":
  - `POST /expenses` (Idempotency-Key, 201 `GroupWriteAck`) and `POST /expenses/preview`;
  - `GET /expenses` (filters and paging), `GET /expenses/{expenseId}`, `GET /positions`, `GET /balances`.
  - New error codes: `INVALID_PERCENTAGE` and `GROUP_EXPENSE_NOT_FOUND`.
  - New capability `groupSharedExpenses`. `groupFinancials` stays `false` until settlements exist.
  - New flag `FEATURE_GROUP_SHARED_EXPENSES`, default `false`; it gates create and preview only.
- **Decisions recorded.**
  - The payer is always the author; a `payerMembershipId` → 400. A `myPersonalPosting` → 409 `FEATURE_DISABLED`,
    never ignored.
  - `BUSINESS_EXPENSES` groups → 409 `FEATURE_DISABLED` until Chunk 11.
  - Creating an expense does not bump the group `revision`. `expectedGroupRevision` is still checked so a stale
    membership/category view is refused.
  - Rounding: floor to paise, then largest remainder, ties by lowest membership ID. Percent inputs keep up to 4 dp
    and must total exactly 100.0000.
  - The idempotency fingerprint is the canonical body: participants sorted and numbers normalized.
- **Locking** (extends §9): users ascending → idempotency record → group row → memberships → category → the payer's
  pair positions, ascending ID (inserted under the group lock) → appends. No path locks a personal account or
  transaction, so there is no cross-ledger lock cycle.
- **Visibility.**
  - Former members see their authored expenses in full and others they took part in as `PERSONAL_SLICE`.
  - They see only their own positions and balance row.
  - An expense from another group → 404 `GROUP_EXPENSE_NOT_FOUND`.
- **Checks.**
  - H2 full suite: first run 194 tests with 1 failure, the stale migration-version assertion in
    `MoneyManagerApplicationTests` (now `13`). Rerun after the fix: 194/194 passed, BUILD SUCCESS.
  - Disposable MySQL 8.0.46 (AccountTests and MoneyManagerApplicationTests excluded, as before): 178 run, 2 failures.
    Both are the carried-forward `AuthenticationTests` timezone cases. All group, expense and V13 migration tests
    passed on MySQL.
  - Postman: collection regenerated (folder 02e). It was not run against a live server.
- **Not implemented.** Corrections and reversals (Chunk 13); settlements, which would make `groupFinancials` true
  (Chunk 14); business claims (Chunk 11); personal linking/projections (Chunk 16); group reports (Chunk 18).
- **Chunk 11 inputs.**
  - Reuse `GroupSplit`, `GroupAccess`, the V13 event table (add a business claim kind/position kind in V14) and the
    `group.expense.*` fingerprint scheme.
  - Lift the `BUSINESS_EXPENSES` refusal only in the business path.
  - Keep the business→employee claim separate from `SHARED_PAIR` positions.
- **Chunk 12 note.** The frontend should gate expense UI on `groupSharedExpenses`, not `groupFinancials`. This
  supersedes the Chunk 09 input that waits for `groupFinancials`.
### Chunk 11 handoff (implemented: business expenses and employee claims backend)

- **Migration `V14__business_expenses.sql`** (additive; V13 constraints are replaced, never edited in place):
  - `group_business_entities`: one stable entity per `BUSINESS_EXPENSES` group (unique `group_id`). It is backfilled
    for existing business groups and created with every new business group. It is never a member, PERSON or MONEY
    account.
  - `group_expenses` and `group_expense_revisions` gain `expense_kind` (SHARED/BUSINESS, default SHARED),
    `business_entity_id` and `claimant_membership_id`, plus a nullable `split_method`. CHECK constraints keep
    SHARED rows split-only and require BUSINESS rows to have no split, an entity, and claimant = author.
  - `group_positions`: `BUSINESS_CLAIM` kind with `business_entity_id` and `employee_membership_id`, unique per
    (group, entity, employee). `SHARED_PAIR` rows are unchanged.
  - `group_financial_events`: a `BUSINESS_CLAIM` event type. Exactly one side is the business (a null member) and
    there is no allocation. Composite FKs tie it to a position and an expense revision of the same entity, at most
    once per expense revision.
- **API.** There are no new endpoints. The group type selects the shape of `POST /groups/{groupId}/expenses` and
  `/expenses/preview`. See API.md "Group business expenses".
  - Body: `amount`, `transactionDate`, `description`, optional `groupCategoryId`, `expectedGroupRevision`, and an
    optional `claimantMembershipId` that must be the caller's membership.
  - Additive response fields: `expenseKind` and `businessClaim` (expense, summary and preview); `groupType` and
    `business` (`BusinessBalance`) on balances. `PositionParty` gains `kind`/`groupId`/`businessEntityId`/`name`.
  - New error code `BUSINESS_REPRESENTATIVE_REQUIRED` (409, archive).
  - New capability `groupBusinessExpenses`. `groupFinancials` stays `false`.
  - New flag `FEATURE_GROUP_BUSINESS_EXPENSES` (`app.features.group-business-expenses`), default `false`. It is
    independent of the shared-expense flag.
- **Decisions recorded.**
  - Posted immediately; there is no approval state. The claimant is always the author. Another claimant → 403
    `GROUP_PERMISSION_DENIED`, and owner/admin claimants are valid.
  - A `split` on a business expense → 400 `errors.split`. A missing `split`, or a `claimantMembershipId`, on a shared
    expense → 400. `payerMembershipId` → 400. `myPersonalPosting` → 409 `FEATURE_DISABLED` (Chunk 16).
  - Business spend = Σ claims. A claim creates no allocation, no colleague share and does not bump the group
    `revision`. The fingerprint schema is `group.business-expense.create.v1`.
  - Sign conventions: member `netOutstanding` is positive when the group owes the member. `business.netOutstanding`
    uses the same convention (negative means the business owes), so business + Σ members = 0.
    `totalLiability` is what the business owes employees.
  - Archive needs, for every employee with a nonzero claim, another active OWNER/ADMIN who can later act for the
    business. This preserves "no person confirms their own reimbursement" for Chunk 14.
  - Former members (left or removed) keep their claims: they see their own expenses, their own claim position and a
    `PERSONAL_SLICE` balance with `business` null. They see no unrelated activity.
  - The business party name is the group's current name; it is not snapshotted.
- **Locking.** Unchanged order: users → idempotency record → group → memberships → category → the claimant's claim
  position (`lockClaim`; inserted under the group lock if missing) → appends. No personal row is locked.
- **Checks.**
  - Focused H2 run (group, migration, capability and feature-flag tests): 51/51 passed.
  - H2 full suite: 203/203 passed, BUILD SUCCESS. `mvn -o package -DskipTests` with no deployment environment
    variables: BUILD SUCCESS.
  - Disposable MySQL 8.0.46 (AccountTests and MoneyManagerApplicationTests excluded, as before): 187 run,
    2 failures. Both are the carried-forward `AuthenticationTests` timezone cases. All business-expense, V14 migration
    (V13 → V14 backfill and constraints), shared-expense and membership tests passed on MySQL.
  - Postman: collection regenerated (folder 02f). It was not run against a live server.
- **Not implemented.** Reimbursement settlements and their confirmation by another representative (Chunk 14);
  corrections and reversals (Chunk 13); private employee-account linking (Chunk 16); group reports (Chunk 18). No
  personal expense, income or account movement is ever written by a business claim.
- **Chunk 12 inputs (frontend).**
  - Gate business UI on `groupBusinessExpenses` and shared UI on `groupSharedExpenses`, both from `/capabilities`.
  - For `BUSINESS_EXPENSES` groups, send no `split`. Render `businessClaim` and the `business` balance block.
    Display backend strings only; do not sum amounts in JavaScript.
  - Explain that member nets are offset by the business entity, and that archive may return
    `BUSINESS_REPRESENTATIVE_REQUIRED`.

### Chunk 12 handoff (implemented in the frontend: shared and business expense UI)

- **Scope.** Frontend only; the backend, its migrations, API.md and Postman are unchanged. It uses the Chunk 10/11
  endpoints exactly as documented: create, preview, list, detail, balances, positions, group categories (list and
  create).
- **Gating.** Posting is gated on `groupSharedExpenses` or `groupBusinessExpenses` according to the group type, plus
  an ACTIVE group and an ACTIVE membership. Reads are not flag-gated. `groupFinancials` is not used.
- **Routes.** `/groups/:groupId/expenses/new` and `/groups/:groupId/expenses/:expenseId`. The group page now shows
  the expenses list, balances and, for shared groups, positions. Former members get the restricted variants
  (own expenses or `PERSONAL_SLICE`, own balance and positions).
- **Arithmetic.** No JavaScript floating-point arithmetic is used on money. Strict lossless schemas parse amounts as
  strings, and request bodies serialise them as exact JSON numbers. Form progress uses exact decimal helpers.
  Canonical shares, rounding text and obligations come only from `POST /expenses/preview`. Post is enabled only
  while the preview matches the exact current payload and `group.revision`.
- **Recovery.** Typed `group-expense-create` records live in the existing single financial slot (same user/API scope
  and Web Lock). Retries reuse the same key and body. Legacy records still parse and retry. Definitive rejections
  follow the existing status-and-code rule. Invalidation is limited to the group's query prefix.
- **Error mapping.** `INVALID_PERCENTAGE`, `GROUP_EXPENSE_NOT_FOUND` and `BUSINESS_REPRESENTATIVE_REQUIRED` are now
  mapped. Stale-state codes reload the group and members, and inactive selections are dropped with a notice.
- **Checks.**
  - `npm test`: 75/75 passed.
  - `npm run lint`: 0 problems.
  - `npm run build`: succeeded.
  - Disposable end-to-end run against MySQL 8.0.46, the V1–V14 backend with all flags on, and the Vite dev server,
    on desktop and at 390×844:
    - equal split of 100.00 (33.34/33.33/33.33), and a percentage split that is blocked at 99.9999% and posts at
      100.0000%;
    - stale membership: a member leaves after the preview, the post gets 409 `REVISION_CONFLICT`, the form reloads
      and drops the member, and a fresh post succeeds;
    - business work expense of 1,000: spend 1,000, liability 1,000, offset text, no split or approval wording;
    - former-member restricted view, an unavailable expense from another participant, and the create page blocked;
    - no horizontal overflow and no console errors.
  - The E2E run found and fixed a crash: Zod 4 runs `.refine` after a failed `.regex`, so a blank amount threw. A
    regression test was added.
- **Not implemented.** Corrections and reversals (Chunk 13), settlements and reimbursement (Chunk 14), personal
  account linking (Chunks 16–17) and group reports (Chunk 18).
- **Chunk 13 inputs.**
  - Add correction and reversal to the detail page (author only), as new typed recovery kinds in the same slot.
  - Reuse `groupExpenseBody`, the preview gating and the group query-prefix invalidation.
  - The list already has a REVERSED status filter.

### Chunk 13 handoff (implemented in both repositories: author corrections, reversals and audit history)

- **Migration V15 `group_expense_corrections` (additive).**
  - `chk_group_financial_event_kind` is replaced to add `SHARE_ADJUSTMENT` (shared pair, no allocation) and
    `CLAIM_ADJUSTMENT` (business claim, no allocation).
  - New unique key `uk_group_financial_event_position_source (expense_id, expense_revision, event_type, position_id)`
    replaces `uk_group_financial_event_source`, so each revision can append one event per affected position.
  - New CHECK `chk_group_expense_revision_change` ties `change_kind` (`CREATED`/`CORRECTED`/`REVERSED`) to the
    status, revision number and required reason.
  - V1–V14 are untouched. Settlements move to V16 and private projection to V17 (tables in sections 4 and 11 updated).
- **API (backend).** These match API.md "Group expense corrections and reversals" exactly:
  - `POST /groups/{id}/expenses/{expenseId}/corrections` and `/corrections/preview`;
  - `POST /groups/{id}/expenses/{expenseId}/reverse` and `/reverse/preview`;
  - `GET /groups/{id}/expenses/{expenseId}/revisions`.
  - Writes require `Idempotency-Key`, `expectedGroupRevision`, `expectedRevision` and a `reason` (1–500 characters).
    They return `GroupWriteAck` with the new expense revision.
  - Fingerprint schemas: `group.expense.correct.v1`, `group.business-expense.correct.v1`, `group.expense.reverse.v1`.
  - Previews are keyless, author-only, and write, lock and reserve nothing. Their `reason` is optional.
  - New error code `409 GROUP_EXPENSE_REVERSED`. Corrections that change nothing → `400` with `errors.replacement`.
- **Decisions.**
  - Only the active author may change an expense. Owners, admins, other members and former authors get
    `403 GROUP_PERMISSION_DENIED`. Archived groups → `409 GROUP_ARCHIVED`. `myPersonalPosting` → `409 FEATURE_DISABLED`.
  - Each change appends an immutable revision (actor, reason, timestamp), the new version's allocations, and one
    adjustment event per affected pair or claim for the difference between the new and current obligation.
    Nothing earlier is updated or deleted, and nothing is clamped. A reduced obligation after an offset creates a
    legitimate reverse obligation, which is the correction credit.
  - A reversal is a `REVERSED` revision that brings every obligation of the expense to zero. It is not a deletion,
    and a reversed expense cannot be changed again.
  - Read models count only `POSTED` heads in totals; positions and balances sum events, so each posting counts once.
    The group `revision` is not bumped by expense changes.
  - The current category may be kept even if it is now inactive. Former participants of the current version may be
    kept or dropped but not added.
  - Revision checks run before the reversed-status check, so a stale caller sees `REVISION_CONFLICT` first.
- **Lock order (`change()`).** Users → idempotency row → group and memberships → category → expense head → positions
  in ascending ID. This is consistent with the section 9 ordering.
- **Settlement hook.** `GroupPositionChangeListener` is called inside the same transaction with the sorted IDs of
  affected positions. The registered production bean `SettlementProposalInvalidationListener` does the following:
  - It requires an active transaction and checks that every position exists and belongs to the group. Otherwise it
    throws, and the write rolls back.
  - It passes `PositionInvalidation` (group, expense, expense revision, cause, and position ID → advanced revision) to
    every `PendingSettlementProposalInvalidator` bean.
  - Until Chunk 14 registers that port's implementation, no proposal can exist, so the invalidated count is 0. The
    advanced position revision already makes any proposal carrying an older `expectedPositionRevision` stale.
  - Lock order is unchanged: the hook only reads positions that the write already holds.
- **Frontend.**
  - Author-only **Correct expense** and **Reverse expense** actions on the detail page, gated by
    `canChangeExpense`, with explanatory denial pages.
  - The correction form starts from the current version (former participants included). It requires a reason and
    shows a server preview: before and after versions, the appended adjustments, and each position before → after.
    An "owe money back" callout appears when a change creates a reverse obligation.
  - The reversal page shows its preview and asks for a reason before a destructive confirmation.
  - The revision history is paginated, newest first, and shows `PERSONAL_SLICE` notices.
  - Typed recovery kinds `group-expense-correct` and `group-expense-reverse` use the existing single slot. Legacy
    records still parse.
  - On conflict, the form restarts from the latest revision with an explanation.
- **Checks.**
  - Backend H2 full suite: 213/213 passed. This includes `GroupExpenseCorrectionTests` 10/10:
    - admin denied, other member denied, author succeeds, inactive author denied;
    - concurrent editors, exact retries and payload mismatch;
    - removed participant keeps historical visibility, decrease/increase, reversal, read-model totals, the credit case;
    - settlement hook registered and its failure rolling back the correction or reversal, followed by a same-key retry;
    - hook guards (outside a transaction, another group's position, missing position).
  - Backend on MySQL 8.0.46 (disposable):
    - First full run, before the hook was registered: the only failures were the 2 baseline `AuthenticationTests`
      timezone cases. Every group test passed, and V15 was applied on a fresh database.
    - Rerun after registering the hook, group and identity suites (`Group*Tests`, `GroupIdentity*Tests`): 66/66
      passed, including `GroupExpenseCorrectionTests` 10/10.
  - `mvn -o -B -ntp package -DskipTests`: succeeded.
  - Frontend `npm test`: 79/79 passed. `npm run lint`: 0 problems. `npm run build`: succeeded.
  - Disposable browser E2E (fresh MySQL 8.0.46, Flyway V1–V15, the backend jar with all flags, the Vite dev server;
    desktop and 390×844):
    - shared correction removing a member, with a server preview of exact shares 150/150 and an "owe money back"
      credit of 100 created by an offsetting expense;
    - a two-tab race: the second save got `REVISION_CONFLICT` and the form reloaded at the new revision;
    - reversal shown as revision 3 with group totals excluding it;
    - owner denied on a member's business claim, in the UI and by direct URL;
    - a business claim corrected from 1,000 to 800 on mobile, with an adjustment of 200 and no horizontal overflow.
  - Postman folder 02g was regenerated. It has not been run live.
- **Limitations.**
  - There are no settlements yet, so the post-payment credit is exercised through an offsetting expense. The hook's
    real proposal invalidation is exercised through a test `PendingSettlementProposalInvalidator`.
  - No personal account linking (Chunks 16–17).
  - The Spring default in-memory user warning at startup is pre-existing and unchanged.
- **Chunk 14 inputs.**
  - Implement `PendingSettlementProposalInvalidator` in the settlement module. Do not add another
    `GroupPositionChangeListener`. Lock proposal rows after the positions, move PENDING settlement and compensation
    proposals on the given positions to the invalidated state, and return the count. Retest with real proposals.
  - Confirmed settlement receipts stay immutable. Corrections after settlement append adjustments; they never
    rewrite receipts.
  - Settlements use migration V16.

### Chunk 14 handoff (implemented: counterpart-confirmed settlement backend)

- **Migration V16 `group_settlements` (additive).**
  - New tables: `group_settlements` (proposals), `group_settlement_receipts` (immutable, one per confirmed
    settlement), `group_settlement_receipt_allocations` (oldest-first provenance), `group_receipt_compensation_heads`
    (mutable head per receipt: revision and compensated amount), `group_settlement_compensations` and the append-only
    `group_settlement_transitions`.
  - `group_financial_events`: `expense_id`/`expense_revision` become nullable, new nullable
    `settlement_receipt_id`/`settlement_compensation_id`, and `chk_group_financial_event_kind` adds `SETTLEMENT` and
    `COMPENSATION` (each with exactly one source reference). Expense events keep their V13–V15 rules. V1–V15 untouched.
- **API (backend).** Matches section 7 ("Settlement and reconciliation APIs") and API.md "Group settlements" exactly:
  - `POST /groups/{id}/settlements` (shared or business body; mixing shapes → `400`), `GET /groups/{id}/settlements`
    (`state`, `positionId`, paging; newest first), `GET /groups/{id}/settlements/{settlementId}`;
  - `POST /groups/{id}/settlements/{settlementId}/confirm|reject|cancel` with
    `{expectedRevision,expectedPositionRevision}`;
  - `POST /groups/{id}/settlements/{settlementId}/compensations` with
    `{expectedReceiptRevision,amount,transactionDate,reason}`;
  - `GET /groups/{id}/settlement-compensations/{compensationId}` and `POST …/confirm|reject|cancel` with
    `{expectedRevision,expectedReceiptRevision}`.
  - Writes require `Idempotency-Key` and return `GroupWriteAck` (`resourceType` `GROUP_SETTLEMENT` /
    `SETTLEMENT_COMPENSATION`; `receiptId` only on a settlement confirmation). Fingerprint schemas
    `group.settlement.{propose|confirm|reject|cancel}.v1` and `group.settlement-compensation.{…}.v1`.
  - Responses: `SettlementSummary`, `Settlement` (with `receipt`, `compensationHead`, `compensations`, `history`),
    `Receipt` (with `allocations`), `CompensationHead` (`revision`, `compensatedAmount`, `uncompensatedAmount`),
    `Compensation`, `Transition`. `positionKind`, `description`, `invalidationCause`, `respondedBy…` and
    `uncompensatedAmount` were added to the section 7 shape for display; nothing carries a personal account ID.
  - Error codes used: `GROUP_SETTLEMENT_NOT_FOUND` (404, also for a compensation), `GROUP_POSITION_NOT_FOUND` (404),
    `SETTLEMENT_PARTY_REQUIRED` (403), `POSITION_STALE`, `SETTLEMENT_STATE_INVALID`, `SETTLEMENT_EXCEEDS_BALANCE`,
    `SELF_CONFIRMATION_FORBIDDEN`, `COMPENSATION_EXCEEDS_RECEIPT`, `BUSINESS_REPRESENTATIVE_REQUIRED`,
    `REVISION_CONFLICT`, `FEATURE_DISABLED` (409).
- **Flag and capability.** `FEATURE_GROUP_SETTLEMENTS` (default `false`; `.env.example`/`docker-compose.yml` false,
  test profile true) gates writes together with the membership and identity flags, not with the expense posting
  flags, so balances stay settleable when posting is off. Capability `groupSettlements` (appended) reports that gate.
  `groupFinancials` is now true only when `groupSharedExpenses`, `groupBusinessExpenses` and `groupSettlements` are all
  true; with any of them off it stays `false` as before.
- **Decisions.**
  - Shared: either pair member proposes; only the other confirms/rejects; only the proposer cancels.
  - Business: the employee (`representedParty:"MEMBER"`) or an active owner/admin other than the employee
    (`"BUSINESS"`) proposes. An employee proposal requires another active owner/admin to exist
    (`BUSINESS_REPRESENTATIVE_REQUIRED`, actionable: appoint an admin). Employee proposal → any such representative
    responds; representative proposal → the employee responds, and the proposer must still be an active owner/admin
    at confirmation. The proposer or the employee confirming their own reimbursement → `SELF_CONFIRMATION_FORBIDDEN`.
  - Former members propose and respond for their own pairs/claims; for non-parties among them records are `404`.
    Archived groups allow settlement and compensation writes (no archive gate on these endpoints).
  - Transition check order: visibility (404) → state → `REVISION_CONFLICT` → `POSITION_STALE` (the position moved
    since the proposal or the caller's read) → authority → amount recheck on confirm.
  - Confirmation appends once under the position lock: position revision +1, receipt, one `SETTLEMENT` event (receiver
    → payer, which offsets the debt), allocations, head at revision 0; then other pending proposals on the position →
    `INVALIDATED` (`SETTLEMENT_CONFIRMED`). Proposals reserve nothing; overpayment and wrong direction are rejected at
    proposal and again at confirmation.
  - Allocations: events are replayed by ID; opposite lots net oldest-first; the receipt pays remaining same-direction
    lots oldest-first (`SETTLED_LOT`) and records the opposite events that had already reduced them
    (`NETTING_OFFSET`, `lotEventId` = the lot), each with source event and expense revision (null for compensation
    sources).
  - Compensation: either receipt party proposes (business rules as above), capped at the uncompensated amount, needs
    `expectedReceiptRevision` = head revision. Confirmation appends one `COMPENSATION` event (payer → receiver,
    restoring the obligation), advances the position and the head, and invalidates pending settlement proposals on the
    position and other pending compensations of the receipt (`COMPENSATION_CONFIRMED`). It checks the receipt cap,
    not current outstanding, so it can cross zero. The original receipt is never changed.
  - Expense-change hook: `GroupSettlementService` implements `PendingSettlementProposalInvalidator`. PENDING settlement
    proposals on affected positions with an older `positionRevision` → `INVALIDATED` (`EXPENSE_CHANGED`, actor null).
    **Deviation from the Chunk 13 input:** compensation proposals are not invalidated by expense changes, because
    their basis is the receipt's compensation head, which an expense change never alters (section 7); competing
    compensations are invalidated when one is confirmed.
  - Read models need no change: positions and `netOutstanding` sum all events, so settlement and compensation count
    exactly once; `totalExpense`, `expenseCount`, `lifetimePaid`, `lifetimeShare` and group reports are unaffected.
    No personal ledger is written.
  - Archive gate (section 6 rule): an employee with a nonzero claim **or a confirmed business receipt that is not fully
    compensated** needs another active owner/admin. This is deliberately strict: most reimbursed receipts stay
    uncompensated, so a sole owner who was reimbursed as an employee must appoint an admin before archiving.
- **Lock order.** `access.write` retry → users → idempotency row → group and memberships (pre-read IDs) → position →
  settlement rows (ascending) → compensation rows → compensation head. The expense hook runs after the expense write
  already holds the positions, so settlement rows are always locked after positions.
- **Checks.**
  - Backend H2 full suite: 223/223 passed, including `GroupSettlementTests` 9/9 (either-party proposal and counterpart
    confirm, two concurrent confirms appending once, competing proposals, replay and payload mismatch, correction
    invalidation and reverse credit after payment, reversal after settlement, former member settlement, business
    reimbursement in both directions, own reimbursement and sole-representative errors, former employee, compensation
    cap and confirmation in shared and business groups) and `GroupSettlementFeatureDisabledTests` 1/1.
  - Backend on disposable MySQL 8.0.46 (`Group*Tests` and every `*Migration*Tests`, V16 applied on a fresh database):
    79/79 passed, including the concurrent-confirm race. The full non-group suite was not rerun on MySQL in this chunk.
  - `mvn -o -B -ntp package -DskipTests`: succeeded.
  - Postman folder 02h was added and the collection regenerated. It has not been run live.
- **Limitations.**
  - Settlements record external payments only; no personal account linking (Chunks 16–17), no notifications.
  - Single-account Postman cannot exercise confirmation; the automated tests do.
  - No frontend yet (Chunk 15); the frontend capability schema is non-strict, so the new `groupSettlements` key is
    accepted.
- **Chunk 15 inputs (frontend).**
  - Gate on `groupSettlements`; settle from a position (`positionId` and its `revision`) with the shared or business
    body; show "records a payment made outside the app; nothing moves until the other side confirms".
  - Show pending proposals to the counterpart with confirm/reject, to the proposer with cancel; map
    `SELF_CONFIRMATION_FORBIDDEN`, `SETTLEMENT_PARTY_REQUIRED`, `BUSINESS_REPRESENTATIVE_REQUIRED`, `POSITION_STALE`,
    `SETTLEMENT_EXCEEDS_BALANCE`, `SETTLEMENT_STATE_INVALID` and `REVISION_CONFLICT` to reload-and-decide flows.
  - Show receipts with allocations, the compensation head and compensations (reason required, capped at
    `uncompensatedAmount`); explain `INVALIDATED` causes.
  - Typed recovery kinds for the eight writes in the existing single slot with same-key retry; invalidate settlement
    list/detail, positions, balances and expense detail queries after confirmations. Amounts come from the backend;
    no floating-point arithmetic.
