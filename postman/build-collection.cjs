const fs = require('node:fs');
const path = require('node:path');

const ref = key => `{{${key}}}`;
const event = (listen, exec) => ({ listen, script: { type: 'text/javascript', exec } });
const collection = {
  info: { name: 'Money Manager | End to end', schema: 'https://schema.getpostman.com/json/collection/v2.1.0/collection.json',
    description: 'Disposable accounts only. Run with OTP_ENABLED=false. Set baseUrl to the HTTPS origin (no trailing slash), mobileNumber to an unused E.164 number you control, and password and changedPassword to distinct strong local environment values. Keep cookies enabled and persist local variable values between folder runs. Financial records remain in the database.' },
  variable: [{ key: 'baseUrl', value: 'https://localhost:8443' }], item: [],
};
let folder;
function group(name) { folder = { name, item: [] }; collection.item.push(folder); }
function add(name, method, route, opts = {}) {
  const { body, status = 200, save, check, csrf, publicRoute, key, pre = [], legacyClient } = opts;
  const [pathname, query] = route.split('?');
  const fullPath = 'api/v1/' + pathname;
  const url = { raw: '{{baseUrl}}/api/v1/' + route, host: ['{{baseUrl}}'], path: fullPath.split('/') };
  if (query) url.query = query.split('&').map(pair => { const [key, value] = pair.split('='); return { key, value }; });
  const header = [];
  const request = { method, url, header, auth: publicRoute ? { type: 'noauth' } :
    { type: 'bearer', bearer: [{ key: 'token', value: '{{accessToken}}', type: 'string' }] } };
  if (csrf) header.push({ key: 'X-CSRF-TOKEN', value: '{{csrfToken}}' });
  if (key) header.push({ key: 'Idempotency-Key', value: `pm-{{runId}}-${key}` });
  if (!publicRoute && !legacyClient) header.push({ key: 'X-Financial-Contract', value: '2' });
  if (body) {
    header.push({ key: 'Content-Type', value: 'application/json' });
    request.body = { mode: 'raw', raw: JSON.stringify(body, null, 2).replace(/"#(\w+)"/g, '{{$1}}'), options: { raw: { language: 'json' } } };
  }
  const tests = [`pm.test(${JSON.stringify(name)}, function () {`,
    Array.isArray(status) ? `  pm.expect(pm.response.code).to.be.oneOf(${JSON.stringify(status)});` : `  pm.response.to.have.status(${status});`,
    '  const result = pm.response.json();', `  pm.expect(result.success).to.equal(${[].concat(status)[0] < 400});`,
    '  pm.expect(result.timestamp).to.be.a("string");'];
  if (check) tests.push('  ' + check);
  if (save) {
    const [variable, field = 'id'] = save.split(':');
    tests.push(`  pm.expect(result.data.${field}).to.${field === 'id' ? 'be.above(0)' : 'be.a("string").and.not.empty'};`,
      `  pm.environment.set('${variable}', result.data.${field});`);
  }
  tests.push('});');
  const scripts = [];
  if (pre.length) scripts.push(event('prerequest', pre));
  scripts.push(event('test', tests));
  folder.item.push({ name, request, event: scripts });
}
const mobile = { mobileNumber: ref('mobileNumber') };
const credentials = password => ({ ...mobile, password: ref(password) });
const auth = (name, route, body, options = {}) => add(name, 'POST', 'auth/' + route, { publicRoute: true, body, ...options });
const csrf = () => add('Get CSRF token and cookie', 'GET', 'auth/csrf', { publicRoute: true, save: 'csrfToken:token' });
const login = (password = 'password') => auth('Login with ' + password, 'login', credentials(password), { csrf: true, save: 'accessToken:accessToken' });
group('01 | Health and direct registration');
add('Health', 'GET', 'health', { publicRoute: true });
add('Profile requires authentication', 'GET', 'users/me', { publicRoute: true, status: 401 });
const registration = { ...credentials('password'), confirmPassword: ref('password') };
auth('Register directly', 'register', registration, { status: 201 });
auth('Reject duplicate registration', 'register', registration, { status: 409 });
auth('Registration SMS is disabled', 'register/send-otp', registration, { status: 404 });
auth('Resend is disabled', 'register/resend-otp', mobile, { status: 404 });
auth('OTP verification is disabled', 'register/verify-otp', { ...mobile, otp: '123456' }, { status: 404 });
auth('Password recovery SMS is disabled', 'forgot-password/send-otp', mobile, { status: 404 });
auth('OTP password reset is disabled', 'forgot-password/reset', { ...mobile, otp: '123456', newPassword: ref('changedPassword'), confirmPassword: ref('changedPassword') }, { status: 404 });

group('02 | Authenticated financial workflow');
csrf(); login();
auth('Rotate refresh cookie', 'refresh', undefined, { csrf: true, save: 'accessToken:accessToken' });
add('Read profile', 'GET', 'users/me');
add('Update profile', 'PUT', 'users/me', { body: { displayName: 'Postman Tester' }, check: 'pm.expect(result.data.displayName).to.equal("Postman Tester");' });
const startRun = ["pm.environment.set('runId', pm.variables.replaceIn('{{$guid}}'));", "const today = new Date().toISOString().slice(0,10);", "pm.environment.set('date',today); pm.environment.set('year',today.slice(0,4)); pm.environment.set('month',Number(today.slice(5,7)));" ];
function account(label, id, type, openingBalance, pre = []) {
  add('Create ' + label, 'POST', 'accounts', { status: 201, save: id, pre, body: { name: `${label} {{runId}}`,
    accountGroup: type ? 'MONEY' : 'PERSON', ...(type && { accountType: type }), openingBalance } });
}
account('Bank', 'bankId', 'BANK', 1000, startRun); account('Wallet', 'walletId', 'WALLET', 0); account('Contact', 'personId', null, 0);
add('List accounts', 'GET', 'accounts?page=0&size=20');
const bank = 'accounts/{{bankId}}';
add('Read bank', 'GET', bank);
add('Rename bank', 'PUT', bank, { body: { name: 'Checking {{runId}}' } });
add('Archive bank', 'PATCH', bank + '/archive', { check: 'pm.expect(result.data.status).to.equal("ARCHIVED");' });
add('Restore bank', 'PATCH', bank + '/restore', { check: 'pm.expect(result.data.status).to.equal("ACTIVE");' });
for (const [type, id] of [['EXPENSE', 'expenseCategoryId'], ['INCOME', 'incomeCategoryId']]) {
  add('Create ' + type + ' category', 'POST', 'categories', { status: 201, save: id, body: { name: `${type} {{runId}}`, type } });
}
const category = 'categories/{{expenseCategoryId}}';
add('List categories', 'GET', 'categories?type=EXPENSE');
add('Read category', 'GET', category);
add('Rename category', 'PUT', category, { body: { name: 'Supplies {{runId}}', type: 'EXPENSE' } });
add('Deactivate category', 'PATCH', category + '/deactivate', { check: 'pm.expect(result.data.status).to.equal("INACTIVE");' });
add('Activate category', 'PATCH', category + '/activate', { check: 'pm.expect(result.data.status).to.equal("ACTIVE");' });

const tx = (type, amount, fields) => ({ type, amount, transactionDate: ref('date'), ...fields });
const expense = tx('EXPENSE', 50, { sourceAccountId: '#bankId', categoryId: '#expenseCategoryId' });
const transaction = (label, body, save) => add(label, 'POST', 'transactions', { key: save, status: 201, body, save });
transaction('Post expense', expense, 'expenseId');
add('Replay identical expense', 'POST', 'transactions', { key: 'expenseId', status: 201, body: expense, check: 'pm.expect(result.data.id).to.equal(Number(pm.environment.get("expenseId")));' });
add('Read expense', 'GET', 'transactions/{{expenseId}}');
add('Correct expense', 'PUT', 'transactions/{{expenseId}}', { key: 'correct', body: { ...expense, amount: 40 }, check: 'pm.expect(Number(result.data.amount)).to.equal(40);' });
add('Reverse corrected expense', 'POST', 'transactions/{{expenseId}}/reverse', { key: 'reverse', check: 'pm.expect(result.data.status).to.equal("REVERSED");' });
transaction('Post income', tx('INCOME', 100, { destinationAccountId: '#bankId', categoryId: '#incomeCategoryId' }), 'incomeId');
transaction('Transfer to wallet', tx('TRANSFER', 25, { sourceAccountId: '#bankId', destinationAccountId: '#walletId' }), 'transferId');
transaction('Lend to contact', tx('LEND', 200, { sourceAccountId: '#bankId', personAccountId: '#personId' }), 'loanId');
transaction('Borrow from contact', tx('BORROW', 80, { destinationAccountId: '#bankId', personAccountId: '#personId' }), 'borrowId');
add('List transactions', 'GET', 'transactions?accountId={{bankId}}');
add('Recent transactions', 'GET', 'transactions/recent?size=5');
for (const [label, original, amount, save] of [['Receive repayment', 'loanId', 50, 'receivedId'], ['Make repayment', 'borrowId', 20, 'paidId']]) {
  add(label, 'POST', 'repayments', { status: 201, key: save, save, body: { originalTransactionId: '#' + original, accountId: '#bankId', amount, transactionDate: ref('date') } });
}
add('List repayments', 'GET', 'repayments');
add('Read repayment', 'GET', 'repayments/{{receivedId}}');
add('Repayments on loan', 'GET', 'transactions/{{loanId}}/repayments', { check: 'pm.expect(result.data.items).to.have.lengthOf(1);' });
add('Outstanding loans for contact', 'GET', 'repayments/outstanding?personAccountId={{personId}}', { check: 'pm.expect(result.data.items).to.have.lengthOf(2);' });
for (const [id, balance] of [['bankId', 985], ['walletId', 25], ['personId', 90]]) {
  add('Verify balance: ' + id, 'GET', `accounts/${ref(id)}/balance`, { check: `pm.expect(Number(result.data.balance)).to.equal(${balance});` });
}
add('Bank statement', 'GET', bank + '/statement');
const period = 'year={{year}}&month={{month}}';
const dates = 'fromDate={{date}}&toDate={{date}}';
for (const view of ['summary', 'accounts', 'recent-transactions', 'monthly-summary?' + period, 'outstanding']) add('Dashboard: ' + view.split('?')[0], 'GET', 'dashboard/' + view);
add('Report: monthly summary', 'GET', 'reports/monthly-summary?' + period);
add('Report: category totals', 'GET', 'reports/category-summary?type=INCOME&' + dates);
add('Report: bank closing balance', 'GET', 'reports/account-statement?accountId={{bankId}}&' + dates, { check: 'pm.expect(Number(result.data.closingBalance)).to.equal(985);' });
add('Report: lending and borrowing', 'GET', 'reports/lending-borrowing?personId={{personId}}');

group('02a | Payments on behalf (requires FEATURE_PERSONAL_OPERATIONS=true; run after 02)');
csrf(); login();
add('Capabilities', 'GET', 'capabilities', { check: 'pm.expect(result.data.financialContract).to.equal(2); pm.expect(result.data.personalExpenseOperations).to.equal(true);' });
const paidForOthers = { kind: 'I_PAID_FOR_OTHERS', paidAmount: 100, ownExpenseAmount: 40, moneyAccountId: '#bankId',
  expenseCategoryId: '#expenseCategoryId', shares: [{ personAccountId: '#personId', amount: 60 }], transactionDate: ref('date') };
const operation = (label, body, keyName, variable) => add(label, 'POST', 'personal-expense-operations', { status: 201, key: keyName, body,
  check: `pm.expect(result.data.operationId).to.be.above(0); pm.environment.set('${variable}', result.data.operationId); pm.environment.set('${variable}Tx', result.data.transactionId);` });
add('Preview effects before posting (writes nothing)', 'POST', 'personal-expense-operations/preview', { body: paidForOthers,
  check: 'pm.expect(result.data.change).to.equal("CREATE"); pm.expect(Number(result.data.moneyEffects[0].change)).to.equal(-100); pm.expect(Number(result.data.moneyEffects[0].balanceAfter)).to.equal(885); pm.expect(Number(result.data.debtEffects[0].outstandingAfter)).to.equal(60); pm.expect(result.data.sufficientFunds).to.equal(true);' });
operation('I paid 100, own share 40, contact owes 60', paidForOthers, 'paidForOthers', 'paidOperationId');
add('Replay identical operation', 'POST', 'personal-expense-operations', { status: 201, key: 'paidForOthers', body: paidForOthers,
  check: 'pm.expect(result.data.operationId).to.equal(Number(pm.environment.get("paidOperationId")));' });
add('Same key with changed payload is rejected', 'POST', 'personal-expense-operations', { status: 409, key: 'paidForOthers', body: { ...paidForOthers, description: 'changed' },
  check: 'pm.expect(result.errorCode).to.equal("IDEMPOTENCY_PAYLOAD_MISMATCH");' });
add('Shares must total the paid amount', 'POST', 'personal-expense-operations', { status: 400, key: 'badSplit', body: { ...paidForOthers, ownExpenseAmount: 41 },
  check: 'pm.expect(result.errorCode).to.equal("INVALID_SPLIT");' });
operation('Contact paid my 30 expense', { kind: 'OTHER_PAID_FOR_ME', attributableAmount: 30, payerPersonAccountId: '#personId',
  expenseCategoryId: '#expenseCategoryId', transactionDate: ref('date') }, 'otherPaid', 'otherOperationId');
add('Read operation', 'GET', 'personal-expense-operations/{{paidOperationId}}', { check: 'pm.expect(result.data.components).to.have.lengthOf(3);' });
add('Operation revisions', 'GET', 'personal-expense-operations/{{paidOperationId}}/revisions', { check: 'pm.expect(result.data[0].changeKind).to.equal("CREATE");' });
add('Transaction detail includes components', 'GET', 'transactions/{{paidOperationIdTx}}', { check: 'pm.expect(result.data.type).to.equal("ON_BEHALF"); pm.expect(Number(result.data.ownExpenseAmount)).to.equal(40);' });
add('Old client is asked to upgrade', 'GET', 'transactions?accountId={{bankId}}', { status: 409, legacyClient: true,
  check: 'pm.expect(result.errorCode).to.equal("CLIENT_UPGRADE_REQUIRED");' });
for (const [id, balance] of [['bankId', 885], ['personId', 120]]) {
  add('Verify balance after operations: ' + id, 'GET', `accounts/${ref(id)}/balance`, { check: `pm.expect(Number(result.data.balance)).to.equal(${balance});` });
}

group('02b | Personal debts, corrections and reversal (run after 02a)');
csrf(); login();
add('Capabilities include debt payments', 'GET', 'capabilities', { check: 'pm.expect(result.data.personalDebtPayments).to.equal(true);' });
const saveDebt = 'const debt = result.data.debts[0]; pm.environment.set("paidDebtRef", debt.debtRef); pm.environment.set("paidDebtRevision", debt.revision);';
add('Read debt reference of the operation', 'GET', 'personal-expense-operations/{{paidOperationId}}', { check: saveDebt });
add('Open personal debts for contact', 'GET', 'personal-debts?status=OPEN&personAccountId={{personId}}',
  { check: 'pm.expect(result.data.items.map(item => item.debtRef)).to.include(pm.environment.get("paidDebtRef"));' });
add('Read debt summary without history', 'GET', 'personal-debts/{{paidDebtRef}}/summary',
{ check: 'pm.expect(result.data.debtRef).to.equal(pm.environment.get("paidDebtRef"));' });
add('Read first page of debt history', 'GET', 'personal-debts/{{paidDebtRef}}/history?page=0&size=1',
{ check: 'pm.expect(result.data.items).to.have.length(1); pm.expect(result.data.items[0].eventKind).to.equal("ORIGIN");' });
const debtPayment = (amount) => ({ expectedRevision: '#paidDebtRevision', amount, moneyAccountId: '#bankId', transactionDate: ref('date') });
const savePayment = 'pm.environment.set("paidDebtRevision", result.data.debt.revision);';
add('Contact repays 20 of 60', 'POST', 'personal-debts/{{paidDebtRef}}/payments', { status: 201, key: 'debtPay20', body: debtPayment(20),
  check: 'pm.expect(result.data.direction).to.equal("RECEIVED"); pm.expect(Number(result.data.debt.signedOutstanding)).to.equal(40); pm.environment.set("debtPaymentId", result.data.paymentId); ' + savePayment });
add('Replay identical debt payment', 'POST', 'personal-debts/{{paidDebtRef}}/payments', { status: 201, key: 'debtPay20',
  body: { ...debtPayment(20), expectedRevision: 0 }, check: 'pm.expect(result.data.paymentId).to.equal(Number(pm.environment.get("debtPaymentId")));' });
add('Overpayment is rejected', 'POST', 'personal-debts/{{paidDebtRef}}/payments', { status: 409, key: 'debtOverpay', body: debtPayment(41),
  check: 'pm.expect(result.errorCode).to.equal("REPAYMENT_EXCEEDS_OUTSTANDING");' });
add('Legacy loans use the repayment API', 'POST', 'personal-debts/loan:{{loanId}}/payments', { status: 409, key: 'debtLegacy', body: debtPayment(1),
  check: 'pm.expect(result.errorCode).to.equal("USE_LEGACY_REPAYMENT");' });
add('Preview correction: contact debt falls by 30 to 10', 'POST', 'personal-expense-operations/{{paidOperationId}}/corrections/preview',
  { body: { expectedRevision: 0, replacement: { ...paidForOthers, ownExpenseAmount: 70, shares: [{ personAccountId: '#personId', amount: 30 }] } },
    check: 'pm.expect(Number(result.data.debtEffects[0].change)).to.equal(-30); pm.expect(Number(result.data.debtEffects[0].outstandingAfter)).to.equal(10); pm.expect(result.data.moneyEffects).to.have.lengthOf(0);' });
add('Correct operation: own share 70, contact 30', 'POST', 'personal-expense-operations/{{paidOperationId}}/corrections', { key: 'correctPaid',
  body: { expectedRevision: 0, reason: 'Contact owed less', replacement: { ...paidForOthers, ownExpenseAmount: 70, shares: [{ personAccountId: '#personId', amount: 30 }] } },
  check: 'pm.expect(result.data.revision).to.equal(1); pm.expect(Number(result.data.debts[0].signedOutstanding)).to.equal(10);' });
add('Stale correction is rejected', 'POST', 'personal-expense-operations/{{paidOperationId}}/corrections', { status: 409, key: 'correctStale',
  body: { expectedRevision: 0, reason: 'Again', replacement: paidForOthers }, check: 'pm.expect(result.errorCode).to.equal("REVISION_CONFLICT");' });
add('Debt history keeps the payment', 'GET', 'personal-debts/{{paidDebtRef}}', { check: 'pm.expect(result.data.history.map(e => e.eventKind)).to.eql(["ORIGIN","PAYMENT","CORRECTION_ADJUSTMENT"]); pm.environment.set("paidDebtRevision", result.data.debt.revision);' });
add('Contact repays remaining 10', 'POST', 'personal-debts/{{paidDebtRef}}/payments', { status: 201, key: 'debtPay10', body: debtPayment(10),
  check: 'pm.expect(result.data.debt.direction).to.equal("SETTLED");' });
add('Preview reversal of contact-paid operation', 'POST', 'personal-expense-operations/{{otherOperationId}}/reverse/preview',
  { body: { expectedRevision: 0 }, check: 'pm.expect(result.data.change).to.equal("REVERSAL"); pm.expect(Number(result.data.debtEffects[0].outstandingAfter)).to.equal(0);' });
add('Reverse contact-paid operation', 'POST', 'personal-expense-operations/{{otherOperationId}}/reverse', { key: 'reverseOther',
  body: { expectedRevision: 0, reason: 'Recorded twice' }, check: 'pm.expect(result.data.status).to.equal("REVERSED");' });
add('Operation revisions after correction', 'GET', 'personal-expense-operations/{{paidOperationId}}/revisions', { check: 'pm.expect(result.data[1].changeKind).to.equal("CORRECTION");' });
add('Dashboard outstanding adds direct debts', 'GET', 'dashboard/outstanding', { check: 'pm.expect(Number(result.data.directPersonalReceivable)).to.equal(0); pm.expect(result.data).to.have.property("combinedReceivable");' });
for (const [id, balance] of [['bankId', 915], ['personId', 90]]) {
  add('Verify balance after debt payments: ' + id, 'GET', `accounts/${ref(id)}/balance`, { check: `pm.expect(Number(result.data.balance)).to.equal(${balance});` });
}

group('02c | Groups identity (requires FEATURE_GROUP_IDENTITY=true; run after 02)');
csrf(); login();
add('Capabilities include Groups identity', 'GET', 'capabilities', { check: 'pm.expect(result.data.groupIdentity).to.equal(true); pm.expect(result.data.groupFinancials).to.equal(result.data.groupSharedExpenses === true && result.data.groupBusinessExpenses === true && result.data.groupSettlements === true);' });
add('Read own Groups identity', 'GET', 'users/me/group-identity', { check: 'pm.environment.set("groupUsername", result.data.activated ? result.data.username : "pm" + pm.environment.get("runId").replace(/-/g, "").slice(0, 20));' });
add('Invalid username is rejected', 'POST', 'users/me/group-identity', { status: 400, body: { username: '1bad name' },
  check: 'pm.expect(result.errorCode).to.equal("USERNAME_INVALID");' });
const codePattern = '/^U[0-9A-HJKMNP-TV-Z]{26}$/';
const refPattern = '/^gu_[0-9A-HJKMNP-TV-Z]{26}$/';
add('Activate Groups (201 first time, 200 if this account is already active)', 'POST', 'users/me/group-identity', { status: [201, 200], key: 'groupActivate',
  body: { username: ref('groupUsername') }, check: `pm.expect(result.data.activated).to.equal(true); pm.expect(result.data.userCode).to.match(${codePattern}); pm.expect(result.data.groupUserRef).to.match(${refPattern}); pm.environment.set("groupUserCode", result.data.userCode); pm.environment.set("groupUserRef", result.data.groupUserRef); pm.environment.set("groupActivationStatus", pm.response.code);` });
add('Replay keyed activation', 'POST', 'users/me/group-identity', { status: [201, 200], key: 'groupActivate', body: { username: ref('groupUsername') },
  check: 'pm.expect(pm.response.code).to.equal(Number(pm.environment.get("groupActivationStatus"))); pm.expect(result.data.userCode).to.equal(pm.environment.get("groupUserCode")); pm.expect(result.data.groupUserRef).to.equal(pm.environment.get("groupUserRef"));' });
add('Same name retry returns the same identity', 'POST', 'users/me/group-identity', { body: { username: ref('groupUsername') },
  check: 'pm.expect(result.data.userCode).to.equal(pm.environment.get("groupUserCode")); pm.expect(result.data.groupUserRef).to.equal(pm.environment.get("groupUserRef"));' });
add('Username cannot be changed', 'POST', 'users/me/group-identity', { status: 409, body: { username: 'changed_name' },
  check: 'pm.expect(result.errorCode).to.equal("GROUP_IDENTITY_IMMUTABLE");' });
add('Exact lookup by user code returns minimal identity', 'POST', 'group-users/lookup', { body: { kind: 'USER_CODE', value: ref('groupUserCode') },
  check: 'pm.expect(Object.keys(result.data).sort()).to.eql(["displayName","groupUserRef","userCode","username"]); pm.expect(result.data.username).to.equal(pm.environment.get("groupUsername")); pm.expect(result.data.groupUserRef).to.equal(pm.environment.get("groupUserRef"));' });
const lookupVariants = ['const name = pm.environment.get("groupUsername");', 'pm.environment.set("groupUsernameUpper", name.toUpperCase());',
  'pm.environment.set("groupUsernamePrefix", name.slice(0, -1));'];
add('Lookup by username is case-insensitive', 'POST', 'group-users/lookup', { body: { kind: 'USERNAME', value: ref('groupUsernameUpper') }, pre: lookupVariants,
  check: 'pm.expect(result.data.userCode).to.equal(pm.environment.get("groupUserCode"));' });
add('A groupUserRef is not a lookup key', 'POST', 'group-users/lookup', { status: 404, body: { kind: 'USER_CODE', value: ref('groupUserRef') },
  check: 'pm.expect(result.errorCode).to.equal("GROUP_USER_NOT_FOUND");' });
add('Prefix lookup finds nothing', 'POST', 'group-users/lookup', { status: 404, body: { kind: 'USERNAME', value: ref('groupUsernamePrefix') },
  check: 'pm.expect(result.errorCode).to.equal("GROUP_USER_NOT_FOUND");' });

group('02d | Groups membership (requires FEATURE_GROUP_MEMBERSHIP=true; run after 02c)');
csrf(); login();
add('Capabilities include Groups membership', 'GET', 'capabilities', { check: 'pm.expect(result.data.groupMembership).to.equal(true); pm.expect(result.data.groupFinancials).to.equal(result.data.groupSharedExpenses === true && result.data.groupBusinessExpenses === true && result.data.groupSettlements === true);' });
const groupBody = { name: 'Postman trip', description: null, type: 'SHARED_EXPENSES', currency: 'INR' };
add('Create group', 'POST', 'groups', { status: 201, key: 'groupCreate', body: groupBody, save: 'groupId',
  check: 'pm.expect(result.data.myMembership.role).to.equal("OWNER"); pm.expect(result.data.myMembership).to.not.have.property("userId"); pm.environment.set("groupRevision", result.data.revision);' });
add('Replay keyed group create', 'POST', 'groups', { status: 201, key: 'groupCreate', body: groupBody,
  check: 'pm.expect(result.data.id).to.equal(Number(pm.environment.get("groupId")));' });
add('Changed payload with same key is rejected', 'POST', 'groups', { status: 409, key: 'groupCreate', body: { ...groupBody, name: 'Other' },
  check: 'pm.expect(result.errorCode).to.equal("IDEMPOTENCY_PAYLOAD_MISMATCH");' });
add('Unsupported currency is rejected', 'POST', 'groups', { status: 400, key: 'groupCreateUsd', body: { ...groupBody, currency: 'USD' },
  check: 'pm.expect(result.errorCode).to.equal("INVALID_CURRENCY");' });
add('List my groups', 'GET', 'groups?page=0&size=20', { check: 'pm.expect(result.data.items.map(g => g.id)).to.include(Number(pm.environment.get("groupId")));' });
add('Create group category', 'POST', 'groups/{{groupId}}/categories', { status: 201, body: { expectedGroupRevision: '#groupRevision', name: 'Food' },
  check: 'pm.expect(result.data.category.name).to.equal("Food"); pm.environment.set("groupRevision", result.data.groupRevision);' });
add('Stale group revision is rejected', 'POST', 'groups/{{groupId}}/categories', { status: 409, body: { expectedGroupRevision: 0, name: 'Travel' },
  check: 'pm.expect(result.errorCode).to.equal("REVISION_CONFLICT");' });
const linkRequestId = ['pm.environment.set("linkRequestId", pm.variables.replaceIn("{{$guid}}"));'];
add('Create invite link (code shown once)', 'POST', 'groups/{{groupId}}/invite-links', { status: 201, pre: linkRequestId,
  body: { expectedGroupRevision: '#groupRevision', clientRequestId: ref('linkRequestId') },
  check: 'pm.expect(result.data.code).to.match(/^G-[A-Za-z0-9_-]{43}$/); pm.environment.set("inviteLinkCode", result.data.code); pm.environment.set("inviteLinkId", result.data.link.id); pm.environment.set("groupRevision", result.data.groupRevision);' });
add('Reusing clientRequestId never replays the code', 'POST', 'groups/{{groupId}}/invite-links', { status: 409,
  body: { expectedGroupRevision: '#groupRevision', clientRequestId: ref('linkRequestId') },
  check: 'pm.expect(result.errorCode).to.equal("INVITE_LINK_SECRET_UNAVAILABLE");' });
add('Listed links omit the code', 'GET', 'groups/{{groupId}}/invite-links', { check: 'pm.expect(result.data.items[0]).to.not.have.property("code");' });
add('Preview own link', 'POST', 'group-invite-links/preview', { body: { code: ref('inviteLinkCode') },
  check: 'pm.expect(result.data.myMembershipStatus).to.equal("ACTIVE");' });
add('Accepting own link joins nothing new', 'POST', 'group-invite-links/accept', { body: { code: ref('inviteLinkCode') },
  check: 'pm.expect(result.data.joined).to.equal(false);' });
add('Unknown link code', 'POST', 'group-invite-links/preview', { status: 404, body: { code: 'G-unknown' },
  check: 'pm.expect(result.errorCode).to.equal("GROUP_INVITATION_NOT_FOUND");' });
add('Revoke invite link', 'POST', 'groups/{{groupId}}/invite-links/{{inviteLinkId}}/revoke', { body: { expectedGroupRevision: '#groupRevision', expectedRevision: 0 },
  check: 'pm.expect(result.data.link.status).to.equal("REVOKED"); pm.environment.set("groupRevision", result.data.groupRevision);' });
add('Owner cannot leave before transfer', 'POST', 'groups/{{groupId}}/leave', { status: 409, body: { expectedGroupRevision: '#groupRevision', expectedMemberRevision: 0 },
  check: 'pm.expect(result.errorCode).to.equal("OWNER_TRANSFER_REQUIRED");' });
add('Archive group', 'POST', 'groups/{{groupId}}/archive', { body: { expectedRevision: '#groupRevision' },
  check: 'pm.expect(result.data.status).to.equal("ARCHIVED"); pm.environment.set("groupRevision", result.data.revision);' });
add('Restore group', 'POST', 'groups/{{groupId}}/restore', { body: { expectedRevision: '#groupRevision' },
  check: 'pm.expect(result.data.status).to.equal("ACTIVE");' });
add('Activity is recorded', 'GET', 'groups/{{groupId}}/activity', { check: 'pm.expect(result.data.items[0].type).to.equal("GROUP_RESTORED");' });

group('02e | Group shared expenses (requires FEATURE_GROUP_SHARED_EXPENSES=true; run after 02d)');
csrf(); login();
add('Capabilities include shared expenses', 'GET', 'capabilities', { check: 'pm.expect(result.data.groupSharedExpenses).to.equal(true); pm.expect(result.data.groupFinancials).to.equal(result.data.groupSharedExpenses === true && result.data.groupBusinessExpenses === true && result.data.groupSettlements === true);' });
add('Read group revision and my membership', 'GET', 'groups/{{groupId}}',
  { check: 'pm.environment.set("groupRevision", result.data.revision); pm.environment.set("myMembershipId", result.data.myMembership.id);' });
add('Search group members including former members', 'GET', 'groups/{{groupId}}/members?search={{groupUsername}}&page=0&size=20',
  { check: 'pm.expect(result.data.items.some(member => member.username === pm.environment.get("groupUsername"))).to.equal(true);' });
add('Read group category', 'GET', 'groups/{{groupId}}/categories?status=ACTIVE&search=Food&page=0&size=20',
  { check: 'pm.expect(result.data.items.length).to.be.above(0); pm.environment.set("groupCategoryId", result.data.items[0].id);' });
const expenseBody = { expectedGroupRevision: '#groupRevision', amount: 250.00, transactionDate: '2026-01-10', description: 'Postman snacks',
  groupCategoryId: '#groupCategoryId', split: { method: 'EQUAL', participants: [{ membershipId: '#myMembershipId' }] } };
add('Preview shared expense (writes nothing)', 'POST', 'groups/{{groupId}}/expenses/preview', { body: expenseBody,
  check: 'pm.expect(result.data.payerShare).to.equal(250); pm.expect(result.data.obligations).to.have.length(0); pm.expect(result.data.rounding.rule).to.equal("LARGEST_REMAINDER_LOWEST_MEMBERSHIP_ID");' });
add('Create shared expense', 'POST', 'groups/{{groupId}}/expenses', { status: 201, key: 'groupExpense', body: expenseBody,
  check: 'pm.expect(result.data.resourceType).to.equal("GROUP_EXPENSE"); pm.environment.set("groupExpenseId", result.data.resourceId);' });
add('Replay keyed expense create', 'POST', 'groups/{{groupId}}/expenses', { status: 201, key: 'groupExpense', body: expenseBody,
  check: 'pm.expect(result.data.resourceId).to.equal(Number(pm.environment.get("groupExpenseId")));' });
add('Changed expense payload with same key is rejected', 'POST', 'groups/{{groupId}}/expenses', { status: 409, key: 'groupExpense',
  body: { ...expenseBody, amount: 251.00 }, check: 'pm.expect(result.errorCode).to.equal("IDEMPOTENCY_PAYLOAD_MISMATCH");' });
add('Another payer is rejected', 'POST', 'groups/{{groupId}}/expenses/preview', { status: 400,
  body: { ...expenseBody, payerMembershipId: '#myMembershipId' }, check: 'pm.expect(result.errorCode).to.equal("VALIDATION_ERROR");' });
add('Personal posting is not available yet', 'POST', 'groups/{{groupId}}/expenses/preview', { status: 409,
  body: { ...expenseBody, myPersonalPosting: { accountId: 1 } }, check: 'pm.expect(result.errorCode).to.equal("FEATURE_DISABLED");' });
add('Exact split must match the amount', 'POST', 'groups/{{groupId}}/expenses/preview', { status: 400,
  body: { ...expenseBody, split: { method: 'EXACT', participants: [{ membershipId: '#myMembershipId', amount: 249.99 }] } },
  check: 'pm.expect(result.errorCode).to.equal("INVALID_SPLIT");' });
add('List group expenses', 'GET', 'groups/{{groupId}}/expenses?page=0&size=20',
  { check: 'pm.expect(result.data.items.map(e => e.id)).to.include(Number(pm.environment.get("groupExpenseId")));' });
add('Get group expense', 'GET', 'groups/{{groupId}}/expenses/{{groupExpenseId}}',
  { check: 'pm.expect(result.data.visibility).to.equal("FULL"); pm.expect(result.data.allocations).to.have.length(1);' });
add('Single-member group has no positions', 'GET', 'groups/{{groupId}}/positions?page=0&size=20',
  { check: 'pm.expect(result.data.items).to.have.length(0);' });
add('Balances reconcile to zero', 'GET', 'groups/{{groupId}}/balances?page=0&size=20',
  { check: 'pm.expect(result.data.visibility).to.equal("FULL"); pm.expect(result.data.members.items.every(m => Number(m.netOutstanding) === 0)).to.equal(true);' });

group('02f | Group business expenses (requires FEATURE_GROUP_BUSINESS_EXPENSES=true; run after 02d)');
csrf(); login();
add('Capabilities include business expenses', 'GET', 'capabilities', { check: 'pm.expect(result.data.groupBusinessExpenses).to.equal(true); pm.expect(result.data.groupFinancials).to.equal(result.data.groupSharedExpenses === true && result.data.groupBusinessExpenses === true && result.data.groupSettlements === true);' });
add('Create business group', 'POST', 'groups', { status: 201, key: 'businessGroupCreate',
  body: { name: 'Postman office', description: null, type: 'BUSINESS_EXPENSES', currency: 'INR' }, save: 'businessGroupId',
  check: 'pm.environment.set("businessGroupRevision", result.data.revision); pm.environment.set("businessMembershipId", result.data.myMembership.id);' });
const claimBody = { expectedGroupRevision: '#businessGroupRevision', amount: 1000.00, transactionDate: '2026-01-10', description: 'Postman client taxi' };
add('Preview business claim (writes nothing)', 'POST', 'groups/{{businessGroupId}}/expenses/preview', { body: claimBody,
  check: 'pm.expect(result.data.expenseKind).to.equal("BUSINESS"); pm.expect(result.data.splitMethod).to.equal(null); pm.expect(result.data.businessClaim.business.kind).to.equal("BUSINESS"); pm.expect(Number(result.data.businessClaim.amount)).to.equal(1000);' });
add('Create business claim', 'POST', 'groups/{{businessGroupId}}/expenses', { status: 201, key: 'businessClaim', body: claimBody,
  check: 'pm.expect(result.data.resourceType).to.equal("GROUP_EXPENSE"); pm.environment.set("businessExpenseId", result.data.resourceId);' });
add('Replay keyed business claim', 'POST', 'groups/{{businessGroupId}}/expenses', { status: 201, key: 'businessClaim', body: claimBody,
  check: 'pm.expect(result.data.resourceId).to.equal(Number(pm.environment.get("businessExpenseId")));' });
add('Changed claim payload with same key is rejected', 'POST', 'groups/{{businessGroupId}}/expenses', { status: 409, key: 'businessClaim',
  body: { ...claimBody, amount: 1001.00 }, check: 'pm.expect(result.errorCode).to.equal("IDEMPOTENCY_PAYLOAD_MISMATCH");' });
add('Split is rejected on a business claim', 'POST', 'groups/{{businessGroupId}}/expenses/preview', { status: 400,
  body: { ...claimBody, split: { method: 'EQUAL', participants: [{ membershipId: '#businessMembershipId' }] } },
  check: 'pm.expect(result.errorCode).to.equal("VALIDATION_ERROR"); pm.expect(result.errors).to.have.property("split");' });
add('Claimant field is rejected on a shared group', 'POST', 'groups/{{groupId}}/expenses/preview', { status: 400,
  body: { ...claimBody, expectedGroupRevision: '#groupRevision', claimantMembershipId: '#businessMembershipId' },
  check: 'pm.expect(result.errorCode).to.equal("VALIDATION_ERROR");' });
add('Get business claim', 'GET', 'groups/{{businessGroupId}}/expenses/{{businessExpenseId}}',
  { check: 'pm.expect(result.data.expenseKind).to.equal("BUSINESS"); pm.expect(result.data.allocations).to.have.length(0); pm.expect(result.data.businessClaim.claimantMembershipId).to.equal(Number(pm.environment.get("businessMembershipId")));' });
add('Business owes the claimant', 'GET', 'groups/{{businessGroupId}}/positions?page=0&size=20',
  { check: 'pm.expect(result.data.items).to.have.length(1); pm.expect(result.data.items[0].kind).to.equal("BUSINESS_CLAIM"); pm.expect(result.data.items[0].debtor.kind).to.equal("BUSINESS"); pm.expect(Number(result.data.items[0].amount)).to.equal(1000);' });
add('Business liability offsets member balances', 'GET', 'groups/{{businessGroupId}}/balances?page=0&size=20',
  { check: 'pm.expect(result.data.groupType).to.equal("BUSINESS_EXPENSES"); pm.expect(Number(result.data.business.totalLiability)).to.equal(1000); pm.expect(result.data.business.offsetsMemberBalances).to.equal(true); pm.expect(Number(result.data.business.netOutstanding) + result.data.members.items.reduce((s, m) => s + Number(m.netOutstanding), 0)).to.equal(0);' });
add('Sole owner with a claim cannot archive', 'POST', 'groups/{{businessGroupId}}/archive', { status: 409,
  body: { expectedRevision: '#businessGroupRevision' }, check: 'pm.expect(result.errorCode).to.equal("BUSINESS_REPRESENTATIVE_REQUIRED");' });

group('02g | Group expense corrections and reversal (author only; run after 02e)');
csrf(); login();
add('Read group revision for corrections', 'GET', 'groups/{{groupId}}', { check: 'pm.environment.set("groupRevision", result.data.revision);' });
const expenseRoute = 'groups/{{groupId}}/expenses/{{groupExpenseId}}';
const replacement = { amount: 300.00, transactionDate: '2026-01-10', description: 'Postman snacks (corrected)',
  groupCategoryId: '#groupCategoryId', split: { method: 'EQUAL', participants: [{ membershipId: '#myMembershipId' }] } };
const correction = { expectedGroupRevision: '#groupRevision', expectedRevision: 0, reason: 'Postman bill total was wrong', replacement };
add('Preview correction (writes nothing)', 'POST', expenseRoute + '/corrections/preview', { body: correction,
  check: 'pm.expect(result.data.changeKind).to.equal("CORRECTED"); pm.expect(Number(result.data.before.amount)).to.equal(250); pm.expect(Number(result.data.after.amount)).to.equal(300); pm.expect(result.data.adjustments).to.have.length(0);' });
add('Correction requires a reason', 'POST', expenseRoute + '/corrections', { status: 400, key: 'groupExpenseCorrectNoReason',
  body: { ...correction, reason: '  ' }, check: 'pm.expect(result.errors).to.have.property("reason");' });
add('Correct expense', 'POST', expenseRoute + '/corrections', { key: 'groupExpenseCorrect', body: correction,
  check: 'pm.expect(result.data.revision).to.equal(1); pm.environment.set("groupCorrectionOperationId", result.data.operationId);' });
add('Replay keyed correction', 'POST', expenseRoute + '/corrections', { key: 'groupExpenseCorrect', body: correction,
  check: 'pm.expect(result.data.operationId).to.equal(Number(pm.environment.get("groupCorrectionOperationId")));' });
add('Stale expense revision is rejected', 'POST', expenseRoute + '/corrections', { status: 409, key: 'groupExpenseCorrectStale',
  body: { ...correction, replacement: { ...replacement, amount: 310.00 } }, check: 'pm.expect(result.errorCode).to.equal("REVISION_CONFLICT");' });
const reversal = { expectedGroupRevision: '#groupRevision', expectedRevision: 1, reason: 'Postman posted twice' };
add('Preview reversal (writes nothing)', 'POST', expenseRoute + '/reverse/preview', { body: reversal,
  check: 'pm.expect(result.data.changeKind).to.equal("REVERSED"); pm.expect(result.data.after).to.equal(null); pm.expect(Number(result.data.before.amount)).to.equal(300);' });
add('Reverse expense', 'POST', expenseRoute + '/reverse', { key: 'groupExpenseReverse', body: reversal,
  check: 'pm.expect(result.data.revision).to.equal(2);' });
add('Reversed expense cannot be corrected', 'POST', expenseRoute + '/corrections', { status: 409, key: 'groupExpenseCorrectReversed',
  body: { ...correction, expectedRevision: 2 }, check: 'pm.expect(result.errorCode).to.equal("GROUP_EXPENSE_REVERSED");' });
add('Revision history is append-only', 'GET', expenseRoute + '/revisions?page=0&size=20',
  { check: 'pm.expect(result.data.items.map(r => r.changeKind)).to.eql(["REVERSED","CORRECTED","CREATED"]); pm.expect(result.data.items[1].reason).to.equal("Postman bill total was wrong"); pm.expect(Number(result.data.items[2].version.amount)).to.equal(250);' });
add('Reversed expense stays visible', 'GET', expenseRoute,
  { check: 'pm.expect(result.data.status).to.equal("REVERSED"); pm.expect(result.data.revision).to.equal(2);' });

group('02h | Group settlements (requires FEATURE_GROUP_SETTLEMENTS=true; run after 02f)');
csrf(); login();
add('Capabilities include settlements', 'GET', 'capabilities', { check: 'pm.expect(result.data.groupSettlements).to.equal(true);' });
add('Read business claim position', 'GET', 'groups/{{businessGroupId}}/positions?page=0&size=20',
  { check: 'pm.expect(result.data.items[0].kind).to.equal("BUSINESS_CLAIM"); pm.environment.set("businessPositionId", result.data.items[0].positionId); pm.environment.set("businessPositionRevision", result.data.items[0].revision);' });
add('No settlements yet', 'GET', 'groups/{{businessGroupId}}/settlements?page=0&size=20', { check: 'pm.expect(result.data.items).to.have.length(0);' });
add('Invalid state filter is rejected', 'GET', 'groups/{{businessGroupId}}/settlements?state=PAID', { status: 400,
  check: 'pm.expect(result.errorCode).to.equal("BAD_REQUEST");' });
const reimbursement = { positionId: '#businessPositionId', expectedPositionRevision: '#businessPositionRevision',
  employeeMembershipId: '#businessMembershipId', direction: 'BUSINESS_TO_EMPLOYEE', amount: 400.00, transactionDate: '2026-01-12', description: 'Postman UPI' };
add('Settlement proposal requires an Idempotency-Key', 'POST', 'groups/{{businessGroupId}}/settlements', { status: 400, body: reimbursement,
  check: 'pm.expect(result.errorCode).to.equal("BAD_REQUEST");' });
add('Mixed shared and business shapes are rejected', 'POST', 'groups/{{businessGroupId}}/settlements', { status: 400, key: 'settlementMixed',
  body: { ...reimbursement, debtorMembershipId: '#businessMembershipId' }, check: 'pm.expect(result.errorCode).to.equal("VALIDATION_ERROR");' });
add('Sole owner cannot propose their own reimbursement', 'POST', 'groups/{{businessGroupId}}/settlements', { status: 409, key: 'settlementSoleOwner',
  body: reimbursement, check: 'pm.expect(result.errorCode).to.equal("BUSINESS_REPRESENTATIVE_REQUIRED");' });
add('Unknown settlement is not found', 'GET', 'groups/{{businessGroupId}}/settlements/999999999', { status: 404,
  check: 'pm.expect(result.errorCode).to.equal("GROUP_SETTLEMENT_NOT_FOUND");' });
add('Claim stays outstanding (proposal attempts change nothing)', 'GET', 'groups/{{businessGroupId}}/balances?page=0&size=20',
  { check: 'pm.expect(Number(result.data.business.totalLiability)).to.equal(1000);' });

group('02i | Group reports (requires GROUP_REPORTS_ENABLED=true; run after 02h)');
csrf(); login();
add('Capabilities include group reports', 'GET', 'capabilities',
  { check: 'pm.expect(result.data.groupReports).to.equal(true);' });
add('Shared group report uses effective revisions', 'GET',
  'groups/{{groupId}}/reports/summary?fromDate=2026-01-01&toDate=2099-12-31',
  { check: 'pm.expect(result.data.visibility).to.equal("FULL"); pm.expect(result.data).to.have.property("totalExpense");' });
add('Group category report', 'GET',
  'groups/{{groupId}}/reports/categories?fromDate=2026-01-01&toDate=2099-12-31',
  { check: 'pm.expect(result.data.visibility).to.equal("FULL"); pm.expect(result.data.categories).to.be.an("array");' });
add('Business report distinguishes reimbursements', 'GET',
  'groups/{{businessGroupId}}/reports/summary?fromDate=2026-01-01&toDate=2099-12-31',
  { check: 'pm.expect(result.data.business).to.have.property("reimbursements"); pm.expect(result.data.business).to.have.property("netReimbursed");' });
add('Dashboard group activity stays separate', 'GET', 'dashboard/group-activity?page=0&size=10',
  { check: 'pm.expect(result.data.activity.items).to.be.an("array");' });

group('03 | Session revocation and password change');
csrf(); login();
auth('Logout this session', 'logout', undefined, { csrf: true });
auth('Logged-out session cannot refresh', 'refresh', undefined, { csrf: true, status: 401 });
login();
auth('Logout all sessions', 'logout-all', undefined, { csrf: true, publicRoute: false });
auth('Revoked session cannot refresh', 'refresh', undefined, { csrf: true, status: 401 });
login();
auth('Change password', 'change-password', { currentPassword: ref('password'), newPassword: ref('changedPassword'), confirmPassword: ref('changedPassword') }, { publicRoute: false });
login('changedPassword');
auth('Restore original password', 'change-password', { currentPassword: ref('changedPassword'), newPassword: ref('password'), confirmPassword: ref('password') }, { publicRoute: false });
login();
auth('End test session', 'logout', undefined, { csrf: true });

fs.writeFileSync(path.join(__dirname, 'Money-Manager.postman_collection.json'), JSON.stringify(collection, null, 2) + '\n');