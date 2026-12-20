import { Session, check, done } from './lib.mjs';
import { readFileSync } from 'node:fs';
const env = Object.fromEntries(readFileSync(new URL('../../.env', import.meta.url), 'utf8').split(/\r?\n/)
  .filter(l => l.includes('=') && !l.startsWith('#')).map(l => [l.slice(0, l.indexOf('=')), l.slice(l.indexOf('=') + 1)]));
const stamp = Date.now();
const pw = 'Str0ng!Passphrase#' + (stamp % 1000);
const mail = (n) => `${n}.${stamp}@example.test`;
const tokenOf = (url) => url.split('/invite/')[1];

if (!env.PLATFORM_E2E_EMAIL || !env.PLATFORM_E2E_PASSWORD) {
  console.log('PLATFORM_E2E_EMAIL / PLATFORM_E2E_PASSWORD missing in .env; skipping platform suite');
  process.exit(0);
}
const P = new Session();
const login = await P.call('POST', '/auth/login', { email: env.PLATFORM_E2E_EMAIL, password: env.PLATFORM_E2E_PASSWORD });
check('platform operator signs in', login.status === 200, login.status);
const T = new Session();
await T.call('POST', '/auth/register', { fullName: 'Tia Tenant', email: mail('tia'), password: pw, companyName: 'Tenant Co ' + stamp });

const denied = await T.call('GET', '/platform/companies');
check('company admins cannot use platform endpoints', denied.status === 403, denied.json);
const list = await P.call('GET', '/platform/companies');
const tenant = list.json.data.find(c => c.displayName === 'Tenant Co ' + stamp);
check('platform lists companies with metadata only', list.status === 200 && tenant && tenant.memberCount === 1 && tenant.status === 'ACTIVE'
  && Object.keys(tenant).every(k => ['id', 'displayName', 'legalName', 'countryCode', 'currency', 'status', 'onboardingStatus', 'createdAt', 'memberCount'].includes(k)), tenant);
const ov = await P.call('GET', '/platform/overview');
check('platform overview counts companies', ov.status === 200 && ov.json.data.companies === list.json.data.length && ov.json.data.byStatus.ACTIVE >= 1, ov.json);
const noData = await P.call('GET', '/employees');
const noData2 = await P.call('GET', `/payroll-runs?companyId=${tenant.id}`);
check('platform operator cannot read tenant workforce data', ![200].includes(noData.status) || noData.json.data.length === 0, [noData.status, noData2.status]);

const badTz = await P.call('POST', '/platform/companies', { displayName: 'Bad Tz', countryCode: 'IN', currency: 'INR', timezone: 'Mars/Base', adminEmail: mail('bad'), adminName: 'Bad Admin' });
check('time zone validated', badTz.status === 400, badTz.json);
const created = await P.call('POST', '/platform/companies', { displayName: 'Assisted Co ' + stamp, countryCode: 'in', currency: 'inr', timezone: 'Asia/Kolkata',
  adminEmail: mail('ada'), adminName: 'Ada Admin' });
check('platform creates a company with an admin invitation', created.status === 201 && created.json.data.inviteUrl.includes('/invite/'), created.json);
const A = new Session();
const acc = await A.call('POST', '/invitations/accept', { token: tokenOf(created.json.data.inviteUrl), fullName: 'Ada Admin', password: pw });
check('first admin accepts the invitation', acc.status === 200 || acc.status === 201, acc.json);
const me = await A.call('GET', '/auth/me');
check('first admin is company admin of the new company', me.json.data.activeCompany?.displayName === 'Assisted Co ' + stamp
  && JSON.stringify(me.json.data).includes('COMPANY_ADMIN'), me.json);
const types = await A.call('GET', '/leave-types');
const settings = await A.call('GET', '/payroll-settings');
check('company defaults are seeded on acceptance', types.status === 200 && types.json.data.length >= 4 && settings.status === 200 && settings.json.data.draft, [types.json, settings.status]);

const noReason = await P.call('POST', `/platform/companies/${tenant.id}/status`, { status: 'SUSPENDED', reason: '' });
check('suspension needs a reason', noReason.status === 400, noReason.json);
const sus = await P.call('POST', `/platform/companies/${tenant.id}/status`, { status: 'SUSPENDED', reason: 'Billing overdue' });
check('platform suspends a company', sus.status === 200 && sus.json.data.status === 'SUSPENDED', sus.json);
const blocked = await T.call('GET', '/memberships');
check('existing sessions of a suspended company are refused', blocked.status === 403 && blocked.json.reason === 'COMPANY_SUSPENDED', blocked.json);
const T2 = T.clone();
await T2.call('POST', '/auth/refresh');
const blocked2 = await T2.call('GET', '/memberships');
check('refreshing during suspension gives no company access', blocked2.status === 403, blocked2.json);
const back = await P.call('POST', `/platform/companies/${tenant.id}/status`, { status: 'ACTIVE', reason: 'Paid' });
await T.call('POST', '/auth/refresh');
const ok = await T.call('GET', '/memberships');
check('reactivated company works again', back.status === 200 && ok.status === 200, [back.json, ok.status]);
const unknown = await P.call('POST', '/platform/companies/00000000-0000-0000-0000-000000000000/status', { status: 'SUSPENDED', reason: 'Nope' });
check('unknown company is 404', unknown.status === 404, unknown.json);

const audit = await P.call('GET', '/platform/audit?limit=20');
check('platform audit shows platform actions', audit.status === 200 && audit.json.data.some(e => e.action === 'COMPANY_STATUS_CHANGED' && e.entityId === tenant.id)
  && audit.json.data.some(e => e.action === 'COMPANY_CREATED' && e.entityId === created.json.data.companyId), audit.json.data?.map(e => e.action));
const tAudit = await T.call('GET', '/platform/audit');
check('tenants cannot read platform audit', tAudit.status === 403, tAudit.json);
done();
