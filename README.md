# Money Manager Backend

Java 21, Spring Boot 4, and Maven are required. No Java 17 runtime should be used for this build: this application has Java 21 source/API usage and the final deployment image must use Eclipse Temurin 21, not Temurin 17. Create an empty MySQL database and set `DB_URL`, `DB_USERNAME`, and `DB_PASSWORD` before starting the application. `DB_URL` defaults to `jdbc:mysql://localhost:3306/money_manager`; database credentials have no defaults.

## Configuration

- Set a cryptographically random `JWT_SECRET` of at least 32 UTF-8 bytes. OTP is disabled by default (`OTP_ENABLED=false`), so no SMS credentials or `OTP_HASH_SECRET` are needed. OTP mode requires a separate random `OTP_HASH_SECRET` of at least 32 UTF-8 bytes.
- `JWT_ACCESS_TOKEN_EXPIRY` defaults to `15m`; `JWT_REFRESH_TOKEN_EXPIRY` defaults to `7d`. OTPs have a fixed six-digit length and five-minute lifetime. Pending registrations expire after `PENDING_REGISTRATION_EXPIRY` (default `30m`).
- OTP requests are limited per normalized mobile number and purpose: `OTP_RESEND_COOLDOWN` defaults to `1m`, `OTP_REQUEST_WINDOW` to `1h`, and `OTP_MAX_REQUESTS` to `5`. Verification is limited to five attempts per code. Apply additional IP/device and global rate limits at the gateway to prevent distributed abuse and SMS pumping.
- `PHONE_DEFAULT_REGION` defaults to `ZZ`, requiring international numbers with a country code. Set an ISO 3166-1 alpha-2 region (for example `IN`) to accept national-format numbers for that region.
- `FRONTEND_ALLOWED_ORIGINS` is a comma-separated list of exact origins (default: `http://localhost:3000`). Use HTTPS origins in production.
- To opt into real OTP delivery, set `OTP_ENABLED=true`, configure `OTP_HASH_SECRET`, and set `SMS_PROVIDER=textbelt` and `SMS_API_KEY=textbelt`. No `SMS_ENDPOINT` is needed. [Textbelt](https://textbelt.com/) advertises one free SMS per day; registration, resends, and password resets share that quota.
- To check delivery, restart the backend, request a registration OTP for a mobile phone you control using its international number, then submit the received code to complete registration. Money Manager generates and verifies the code; Textbelt only transports it. Provider acceptance is not proof of handset delivery. Confirm [destination support](https://docs.textbelt.com/faq/sending-and-receiving-messages) before rollout.
- The existing `SMS_PROVIDER=http` adapter still requires an HTTPS `SMS_ENDPOINT` and bearer `SMS_API_KEY` and posts JSON containing `mobileNumber` and `message`. `SMS_PROVIDER=noop` is permitted only with the `dev` or `test` profile; it does not deliver or expose OTPs.
- `STORAGE_PROVIDER` and `STORAGE_LOCATION` remain placeholders for a future feature.

Run `mvn spring-boot:run` to start the application and `mvn test` for automated tests with an in-memory H2 database.

## Authentication

Register with `POST /api/v1/auth/register` using `mobileNumber`, `password`, and `confirmPassword`. A `201` means the account can log in immediately. The number is normalized but ownership is not verified; `mobileVerified` stays `false`. Passwords must contain at least 12 characters, an uppercase letter, a lowercase letter, and a digit, and must not exceed 72 UTF-8 bytes.

When `OTP_ENABLED=true`, direct registration is disabled and the `register/send-otp`, `register/resend-otp`, and `register/verify-otp` flow is used instead. Accounts created without verification cannot log in or refresh in OTP mode; plan a verification migration before switching an existing deployment back on. Without OTP, someone can register a number they do not own.

For browser clients, first call `GET /api/v1/auth/csrf` with credentials enabled. Retain the returned `data.token` in memory and send it as `X-CSRF-TOKEN` along with the CSRF cookie on login, refresh, logout, and logout-all. Login accepts `mobileNumber` and `password`, returns an access token and profile in the response envelope, and sets a Secure, HttpOnly refresh cookie. Use `Authorization: Bearer <access-token>` for protected endpoints. Refresh rotates the cookie; replaying a revoked refresh token revokes all refresh sessions for that user. Logout revokes the cookie's session; logout-all requires a bearer token and revokes all sessions. Cookie-based requests require HTTPS and a browser configuration that permits the relevant cookies; the frontend must send credentials on cross-origin requests.

Forgot-password recovery is disabled while OTP is off. `POST /api/v1/auth/change-password` remains available with a bearer token, `currentPassword`, `newPassword`, and `confirmPassword`. Password changes revoke all refresh sessions; already issued access tokens remain usable until expiry.

`GET /api/v1/health` and the explicitly listed authentication endpoints are public; all other endpoints require a valid access token.

## User Profile

`GET /api/v1/users/me` returns the authenticated user's ID, mobile number, verification and account status, creation time, last successful login time, and display name. `lastLoginAt` is null until a successful login is recorded; existing accounts are not backfilled.

`PUT /api/v1/users/me` accepts only `{"displayName":"Alice Smith"}`. The name is required, must be at most 100 characters, and may contain letters, combining marks, digits, spaces, periods, commas, apostrophes, and hyphens. Leading and trailing spaces are trimmed. Other fields are rejected, and both endpoints derive ownership solely from the bearer token.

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

## Reports

`GET /api/v1/reports/monthly-summary?year=2026&month=1` reports posted income and expense transaction totals and count for a UTC calendar month. `GET /api/v1/reports/category-summary` requires `type` (`INCOME` or `EXPENSE`) and inclusive ISO `fromDate` and `toDate` parameters and returns category totals, counts, and percentages of the report total.

`GET /api/v1/reports/account-statement` requires `accountId`, `fromDate`, and `toDate`, with zero-based `page` and `size` (default 20, maximum 100). Opening balance is the account opening balance plus entries for transaction dates before the period. Each item contains debit, credit, signed movement, transaction data, and running balance. The report uses chronological transaction date, creation timestamp, and entry ID order. Closing balance includes all entries from the entire selected inclusive period. Person-account items identify positive movements as receivable and negative movements as payable.

`GET /api/v1/reports/lending-borrowing` summarizes original lend/borrow transactions and valid posted repayments. Optional filters are `personId`, `type`, `status`, `dueDate`, and `overdue`, plus `page` and `size`. Individual outstanding records include original amount, repaid amount, remaining amount, person account, dates, status, and overdue state. Report DTOs contain primitive and structured values suitable for future CSV, Excel, or PDF rendering without additional export libraries.

## Dashboard

All dashboard endpoints require a bearer token. `GET /api/v1/dashboard/summary` returns money, receivables, payables, net financial position, and income and expenses for the current UTC calendar month. Money and person totals use opening balances plus ledger entries, including archived accounts; custom tracking accounts are excluded. Person receivables and payables are calculated from each person's net balance.

`GET /api/v1/dashboard/accounts` returns money and person accounts separately with their current ledger balances and status. `GET /api/v1/dashboard/recent-transactions` returns up to ten transactions ordered by transaction date, creation timestamp, and ID descending, including reversed transactions with their status and related names.

`GET /api/v1/dashboard/monthly-summary` accepts optional `year` (1-9999) and `month` (1-12), each defaulting to the current UTC value. It includes only posted income and expense transactions whose transaction dates fall within the selected calendar month. Transfers, loans, repayments, and reversed transactions are excluded.

`GET /api/v1/dashboard/outstanding` summarizes posted loans and valid repayments by direction. Its receivable and payable totals are loan amounts less repayments, without netting opposite-direction loans or including person-account opening balances; therefore they can differ from the net person balances in the summary.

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

Tables: `users`, `pending_registrations`, `otp_verifications`, `refresh_tokens`, `categories`, `accounts`, `financial_transactions`, `account_entries`, `transaction_revisions`, `financial_write_requests`, `transaction_dependencies`, `financial_transaction_categories`, `repayments`.

## Local Setup

1. Install JDK 21 and Maven 3.10+.
2. Copy `.env.example` to `.env`; never commit populated secrets.
3. For local MySQL, set `DB_URL=jdbc:mysql://localhost:3306/money_manager`, plus the matching `DB_USERNAME` and `DB_PASSWORD`. Replace the container-oriented `DB_URL` copied from `.env.example`.
4. Set a random `JWT_SECRET` of at least 32 bytes. Generate one with `node -p "require('node:crypto').randomBytes(48).toString('base64')"`. Generate a separate `OTP_HASH_SECRET` only when enabling OTP.
5. Run `mvn spring-boot:run`. The project-root `.env` is now loaded automatically; restart after changing it. Process environment variables retain Spring's normal higher precedence.
6. Run `mvn test` for H2 integration tests.

## Console Logging

Application logs go to the console. Each request that reaches the application records its HTTP method, matched route template (or `unmatched`), status, and duration. Use the `X-Request-Id` response header to find related log entries.

Set `APP_LOG_LEVEL=DEBUG` in the project-root `.env` and restart for application error codes and diagnostic exception frames. The default is `INFO`; client errors are logged at `WARN` and server errors at `ERROR`. Request diagnostics omit query strings, bodies, and incoming header values. Requests rejected by Tomcat before reaching the application are logged separately by Tomcat.

## Docker

Docker builds use Eclipse Temurin 21 because this repository uses Java 21 and Spring Boot 4; Java 17 cannot run this artifact.

```bash
cp .env.example .env
docker compose up --build
```

The application defaults to port 8080 and MySQL is mapped to host port 3307. Secrets are environment variables and are not copied into the image. OTP and SMS delivery are disabled by default.

API inventory is in [API.md](API.md).

## Postman end-to-end tests

Import [the Money Manager collection](postman/Money-Manager.postman_collection.json) into Postman. Use a disposable database or test account: the collection changes passwords and creates permanent financial history.

1. Select a local Postman environment. Set `baseUrl` to the backend's **HTTPS origin** without `/api/v1` or a trailing slash. The default `https://localhost:8443` is an example, not a server started by Compose. Use a trusted TLS proxy or a TLS-enabled backend; plain HTTP cannot reliably exercise the Secure refresh and CSRF cookies. Leave Postman's cookie jar enabled.
2. Set local values for `mobileNumber` (an unused E.164 number you control), `password`, and `changedPassword`. The two passwords must differ and each must have at least 12 characters, an uppercase letter, a lowercase letter, and a digit (maximum 72 UTF-8 bytes). Do not share the environment, tokens, passwords, or OTPs.
3. Use `OTP_ENABLED=false`. Run folder 01 for direct registration and checks that OTP endpoints are disabled, or skip it for an existing test account.
4. Run folder 02 for login, refresh, and the financial workflow. It checks closing balances of 985 (bank), 25 (wallet), and 90 (contact).
5. Run folder 03 for session revocation and password changes. It restores the original password before logout. Clear sensitive local variables and cookies afterwards.