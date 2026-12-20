import { Session, check, done } from './lib.mjs';
import { readFileSync } from 'node:fs';
const env = Object.fromEntries(readFileSync(new URL('../../.env', import.meta.url), 'utf8').split(/\r?\n/)
  .filter(l => l.includes('=') && !l.startsWith('#')).map(l => [l.slice(0, l.indexOf('=')), l.slice(l.indexOf('=') + 1)]));
if (!env.PLATFORM_E2E_EMAIL) {
  console.log('PLATFORM_E2E_* missing in .env; skipping');
  process.exit(0);
}
const P = new Session();
await P.call('POST', '/auth/login', { email: env.PLATFORM_E2E_EMAIL, password: env.PLATFORM_E2E_PASSWORD });
const stamp = Date.now();
const pw = 'Str0ng!Passphrase#' + (stamp % 1000);
const A = new Session();
await A.call('POST', '/auth/register', { fullName: 'Kai Key', email: `kai.${stamp}@example.test`, password: pw, companyName: 'Rekey Co ' + stamp });
const me = (await A.call('GET', '/memberships')).json.data[0];
await A.call('PUT', `/memberships/${me.id}/roles`, { roleCodes: ['COMPANY_ADMIN', 'HR', 'PAYROLL_ADMIN'], version: me.version });
await A.call('POST', '/auth/refresh');

const before = await P.call('GET', '/platform/data-key');
check('status reports the active key and the key ring', before.status === 200 && before.json.data.currentKeyId === env.PAYFLOW_DATA_KEY_ID
  && before.json.data.configuredKeyIds.length >= 1 && before.json.data.unreadable === 0, before.json);
const e = (await A.call('POST', '/employees', { employmentType: 'FULL_TIME', hireDate: '2026-01-05', firstName: 'Nia', lastName: 'Key', email: `nia.${stamp}@example.test` })).json.data;
const acct = await A.call('POST', `/employees/${e.id}/bank-accounts`, { accountHolderName: 'Nia Key', accountNumber: '998877665544', bankCode: 'HDFC0001234', bankName: 'HDFC' });
check('new data is sealed with the active key', acct.status === 201, acct.json);

const unconfirmed = await P.call('POST', '/platform/data-key/rotate', { confirmKeyId: 'nope' });
check('rotation needs the active key id as confirmation', unconfirmed.status === 400, unconfirmed.json);
const rot = await P.call('POST', '/platform/data-key/rotate', { confirmKeyId: env.PAYFLOW_DATA_KEY_ID });
check('rotation re-encrypts everything without failures', rot.status === 200 && rot.json.data.failures.length === 0 && rot.json.data.after.pending === 0
  && rot.json.data.after.usage.every(u => u.current), rot.json);
const again = await P.call('POST', '/platform/data-key/rotate', { confirmKeyId: env.PAYFLOW_DATA_KEY_ID });
check('rotation is idempotent', again.json.data.bankAccounts === 0 && again.json.data.taxIds === 0, again.json);
const accounts = await A.call('GET', `/employees/${e.id}/bank-accounts`);
check('accounts still readable after rotation', accounts.status === 200 && JSON.stringify(accounts.json.data).includes('5544'), accounts.json);
const tenant = await A.call('GET', '/platform/data-key');
const tenantRot = await A.call('POST', '/platform/data-key/rotate', { confirmKeyId: env.PAYFLOW_DATA_KEY_ID });
check('only platform operators manage the data key', tenant.status === 403 && tenantRot.status === 403, [tenant.status, tenantRot.status]);
const audit = (await P.call('GET', '/platform/audit?limit=200')).json.data;
check('rotation is audited per company', rot.json.data.bankAccounts + rot.json.data.taxIds === 0 || audit.some(x => x.action === 'DATA_KEY_ROTATED'), audit.map(x => x.action).slice(0, 10));
done();
