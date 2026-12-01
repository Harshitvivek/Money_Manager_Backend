# Chunk 19 Regression Verification

## Result

The automated H2 and frontend checks pass. This is not a release-readiness
certification: the complete seeded multi-user scenario and full authenticated
browser/accessibility matrix remain outstanding.

## Checks run

| Check | Result | Scope and limitations |
| --- | --- | --- |
| Backend `mvn test` | **228 passed, 0 failed** | Full H2 suite after the projection fixes. Includes group identity, membership, shared and business expenses, corrections, settlements, and the three private-projection integration cases. |
| Backend `mvn package -DskipTests` | **Passed** | Packaging/build check; tests were skipped in this command because the full suite had just passed. |
| Focused `mvn -Dtest=GroupProjectionTests test` | **3 passed, 0 failed** | H2 checks for shared private projection, business claimant receivable without a private expense row, and atomic rollback when an explicitly selected account is invalid. |
| Frontend `npm test` | **97 passed, 0 failed** | Includes API contract, authorization affordance, exact amount serialization, recovery, projection, reports, settlements, and PWA dirty-form tests. |
| Frontend `npm run lint` | **Passed** | ESLint. |
| Frontend `npm run build` | **Passed** | Vite/PWA production build. Rollup emitted existing Zod annotation-position warnings; no build errors. |
| Disposable MySQL migration/legacy-data suite | **5 passed, 0 failed** | MySQL 8.0.46, isolated schema `money_manager_chunk19`, bound to `127.0.0.1:33319`; migration/legacy-data cases ran against disposable data. |
| Disposable MySQL lifecycle/concurrency/idempotency suite | **87 passed, 0 failed** | Same isolated MySQL instance. This run preceded the final private-projection bind-count/read-model fixes; those specific changes were not rerun on MySQL. |
| Browser smoke check | **Partial** | Local H2-backed app; anonymous login form rendered after the expected unauthenticated refresh response. At 360, 768, and 1280 CSS px, document width equaled viewport width. First Tab focused the mobile-number input. No authenticated group or financial form was exercised. |

The disposable MySQL instance used a separate datadir/schema and a
schema-scoped test user; the existing `MySQL80` service was not used or
stopped. No production account or database was changed.

The first browser attempt loaded a stale build with its previous remote API
base. Its CORS preflight for session initialization was blocked before the API
request could run; no credentials, request body, or write was sent. The build
was then rebuilt with the local `/api/v1` proxy and browser checks continued
against the isolated H2 backend.

## Regression matrix

| Feature area | Existing automated coverage | Remaining verification |
| --- | --- | --- |
| Authentication and activation | `AuthenticationTests`, `GroupIdentityTests`, and activation-race tests | No single seeded cross-feature run with all requested personas. |
| Membership, invitations, roles, archive/readmission | `GroupMembershipTests` and MySQL lifecycle/concurrency cases | Full guessed-ID/privacy matrix and the complete concurrent readmission scenario are not covered by one end-to-end seed. |
| Shared splits and author corrections | `GroupSplitTests`, `GroupExpenseTests`, `GroupExpenseCorrectionTests` | Full browser workflow and end-to-end report reconciliation with the same seeded users remain outstanding. |
| Business claims and settlements | `GroupBusinessExpenseTests`, `GroupSettlementTests` | Full employee/owner/admin seeded workflow, including later private reconciliation, was not run as one scenario. |
| Private projections | `GroupProjectionTests` (3 focused H2 cases) | MySQL rerun after the final fix, settlement/compensation projection, and a multi-user reconciliation-failure/recovery scenario remain outstanding. |
| Frontend group workflows and PWA | Frontend test suite (97 tests), including projections/recovery and PWA dirty-form guard | Browser validation of authenticated flows, mobile dialogs, dirty-form update deferral, and PWA behavior across an actual app update remains outstanding. |
| Reports and dashboard privacy | Frontend group report/activity contract tests; the backend suite includes the group-report feature-disabled test | Backend report correctness and visibility for all group roles are not verified by a dedicated active-feature integration test in this run. |

## Changes made for regression findings

- Fixed an extra JDBC bind argument in the private expense reconciliation
  status update. It caused valid private projection writes to be translated
  into `GROUP_WRITE_CONFLICT`; the focused H2 tests now pass.
- Do not retain a zero-value current personal-expense projection row. Business
  claims continue to create the claimant's private business receivable, but
  do not appear as a personal expense.
- Frontend PWA updates are user-prompted and defer reload while a marked
  financial form is dirty. This is covered by the focused frontend test.

No database migration or API contract change was made in this regression
chunk.

## Reproduction and follow-up

For H2, use the backend's `test` profile and `mvn test`; ensure no production
datasource overrides are present, as described in the backend README. Run
`mvn -Dtest=GroupProjectionTests test` for the focused projection cases.

For MySQL, provision a fresh local MySQL 8 schema and a schema-scoped user,
bind it only to loopback, and provide disposable connection settings to the
test process. Never reuse production credentials or data. The final projection
fix still needs this MySQL rerun.

Before calling Chunk 19 complete, add/run a reproducible seeded scenario for
users A/B/C and business owner/admin/employee, and complete authenticated
browser checks for lifecycle, expenses, corrections, settlements,
reconciliation, privacy, keyboard/dialog behavior, and responsive layouts.
