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
  const { body, status = 200, save, check, csrf, publicRoute, key, pre = [] } = opts;
  const [pathname, query] = route.split('?');
  const fullPath = 'api/v1/' + pathname;
  const url = { raw: '{{baseUrl}}/api/v1/' + route, host: ['{{baseUrl}}'], path: fullPath.split('/') };
  if (query) url.query = query.split('&').map(pair => { const [key, value] = pair.split('='); return { key, value }; });
  const header = [];
  const request = { method, url, header, auth: publicRoute ? { type: 'noauth' } :
    { type: 'bearer', bearer: [{ key: 'token', value: '{{accessToken}}', type: 'string' }] } };
  if (csrf) header.push({ key: 'X-CSRF-TOKEN', value: '{{csrfToken}}' });
  if (key) header.push({ key: 'Idempotency-Key', value: `pm-{{runId}}-${key}` });
  if (body) {
    header.push({ key: 'Content-Type', value: 'application/json' });
    request.body = { mode: 'raw', raw: JSON.stringify(body, null, 2).replace(/"#(\w+)"/g, '{{$1}}'), options: { raw: { language: 'json' } } };
  }
  const tests = [`pm.test(${JSON.stringify(name)}, function () {`, `  pm.response.to.have.status(${status});`,
    '  const result = pm.response.json();', `  pm.expect(result.success).to.equal(${status < 400});`,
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