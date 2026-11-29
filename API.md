# API Inventory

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

## Profile
- `GET /api/v1/users/me`
- `PUT /api/v1/users/me`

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

## Authentication
Send `Authorization: Bearer <access-token>` for authenticated endpoints. Refresh cookie operations require the `__Host-refresh` HttpOnly Secure SameSite=None cookie and CSRF token. Financial writes require `Idempotency-Key`.
