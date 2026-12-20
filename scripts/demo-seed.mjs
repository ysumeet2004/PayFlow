import { readFileSync, appendFileSync } from 'node:fs';
import { randomBytes } from 'node:crypto';
import { Session } from './e2e/lib.mjs';

const envPath = new URL('../.env', import.meta.url);
const env = Object.fromEntries(readFileSync(envPath, 'utf8').split(/\r?\n/).filter(l => l.includes('=') && !l.startsWith('#'))
  .map(l => [l.slice(0, l.indexOf('=')), l.slice(l.indexOf('=') + 1)]));
if (env.DEMO_ADMIN_EMAIL) {
  console.log('demo company already seeded; sign in with DEMO_* from .env');
  process.exit(0);
}
const stamp = Date.now().toString(36);
const pw = 'Demo-' + randomBytes(12).toString('base64url');
const mail = (n) => `${n}.${stamp}@demo.example`;
const tokenOf = (url) => url.split('/invite/')[1];
const must = (r, what) => { if (r.status >= 300) throw new Error(what + ' failed: ' + r.status + ' ' + JSON.stringify(r.json)); return r.json.data; };

const ADMIN = new Session();
must(await ADMIN.call('POST', '/auth/register', { fullName: 'Riya Kapoor', email: mail('riya'), password: pw, companyName: 'Northwind Labs' }), 'register');
const me = must(await ADMIN.call('GET', '/memberships'), 'memberships')[0];
must(await ADMIN.call('PUT', `/memberships/${me.id}/roles`, { roleCodes: ['COMPANY_ADMIN', 'HR', 'PAYROLL_ADMIN'], version: me.version }), 'roles');
await ADMIN.call('POST', '/auth/refresh');

const dept = {};
for (const [code, name] of [['ENG', 'Engineering'], ['DES', 'Design'], ['OPS', 'Operations'], ['FIN', 'Finance']]) {
  dept[code] = must(await ADMIN.call('POST', '/departments', { name, code }), 'department ' + code);
}
const draft = must(await ADMIN.call('GET', '/payroll-settings'), 'settings').draft;
const saved = must(await ADMIN.call('PUT', '/payroll-settings/draft', { effectiveFrom: '2026-04-01', payDayRule: 'LAST_WORKING_DAY', cutoffDayOffset: 0,
  prorationBasis: 'CALENDAR_DAYS', standardMinutesPerDay: 480, overtimeEnabled: false, overtimeMultiplier: 1.5, overtimeBaseComponentCode: 'BASIC',
  netRounding: 'NEAREST_1', separationOfDuties: true, publishPayslipsOn: 'FINALIZATION', missingAttendancePolicy: 'PRESENT',
  workingDays: ['MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY'], version: draft.version }), 'settings draft');
must(await ADMIN.call('POST', '/payroll-settings/draft/activate', { version: saved.draft.version }), 'settings activate');

const people = [
  ['Arjun', 'Mehta', 'ENG', 2400000, null], ['Asha', 'Menon', 'ENG', 1800000, 'Arjun'], ['Kabir', 'Singh', 'ENG', 1500000, 'Arjun'],
  ['Neha', 'Rao', 'ENG', 1350000, 'Arjun'], ['Ishaan', 'Gupta', 'DES', 1200000, null], ['Meera', 'Iyer', 'DES', 1100000, 'Ishaan'],
  ['Dev', 'Patel', 'OPS', 900000, null], ['Sara', 'Khan', 'OPS', 780000, 'Dev'], ['Vikram', 'Nair', 'FIN', 1600000, null],
  ['Tara', 'Bose', 'FIN', 1000000, 'Vikram'],
];
const emp = {};
let n = 0;
for (const [first, last, d, ctc, manager] of people) {
  n++;
  const e = must(await ADMIN.call('POST', '/employees', { employmentType: 'FULL_TIME', hireDate: n === 10 ? '2026-12-01' : '2025-0' + (1 + (n % 8)) + '-05', firstName: first,
    lastName: last, email: mail(first.toLowerCase()), departmentId: dept[d].id, reportingManagerId: manager ? emp[manager].id : undefined }), 'employee ' + first);
  emp[first] = e;
  must(await ADMIN.call('POST', `/employees/${e.id}/salary`, { annualCtc: String(ctc), effectiveFrom: e.hireDate > '2026-04-01' ? e.hireDate : '2026-04-01', reason: 'JOINING' }), 'salary ' + first);
  if (first !== 'Sara') {
    must(await ADMIN.call('POST', `/employees/${e.id}/bank-accounts`, { accountHolderName: `${first} ${last}`, accountNumber: String(500000000000 + n * 7919), bankCode: 'HDFC000' + (1000 + n), bankName: 'HDFC Bank' }), 'bank ' + first);
  }
}
const accept = async (body, name) => {
  const inv = must(await ADMIN.call('POST', '/invitations', body), 'invite ' + name);
  const S = new Session();
  must(await S.call('POST', '/invitations/accept', { token: tokenOf(inv.inviteUrl), fullName: name, password: pw }), 'accept ' + name);
  return S;
};
const FIN = await accept({ email: emp.Vikram.email, roleCodes: ['EMPLOYEE', 'FINANCE'], employeeId: emp.Vikram.id }, 'Vikram Nair');
const MGR = await accept({ email: emp.Arjun.email, roleCodes: ['EMPLOYEE', 'MANAGER'], employeeId: emp.Arjun.id }, 'Arjun Mehta');
const EMP = await accept({ email: emp.Asha.email, roleCodes: ['EMPLOYEE'], employeeId: emp.Asha.id }, 'Asha Menon');

const types = must(await EMP.call('GET', '/leave-types'), 'leave types');
const CL = types.find(t => t.code === 'CL');
must(await EMP.call('POST', '/me/leave/requests', { leaveTypeId: CL.id, startDate: '2026-12-28', endDate: '2026-12-29', reason: 'Family visit' }), 'leave request');

const period = must(await ADMIN.call('POST', '/payroll-periods', { code: '2026-11' }), 'period');
let run = must(await ADMIN.call('POST', `/payroll-periods/${period.id}/runs`, {}), 'run');
run = must(await ADMIN.call('POST', `/payroll-runs/${run.id}/calculate`, { version: run.version }), 'calculate');
for (const w of must(await ADMIN.call('GET', `/payroll-runs/${run.id}/exceptions`), 'exceptions').filter(x => x.status === 'OPEN' && x.severity === 'WARNING')) {
  await ADMIN.call('POST', `/payroll-exceptions/${w.id}/acknowledge`, { note: 'Reviewed', version: w.version });
}
run = must(await ADMIN.call('GET', `/payroll-runs/${run.id}`), 'run');
run = must(await ADMIN.call('POST', `/payroll-runs/${run.id}/submit`, { version: run.version }), 'submit');
run = must(await FIN.call('POST', `/payroll-runs/${run.id}/approve`, { version: run.version }), 'approve');
run = must(await ADMIN.call('POST', `/payroll-runs/${run.id}/finalize`, { version: run.version }), 'finalize');
const dec = must(await ADMIN.call('POST', '/payroll-periods', { code: '2026-12' }), 'december period');
let dRun = must(await ADMIN.call('POST', `/payroll-periods/${dec.id}/runs`, {}), 'december run');
must(await ADMIN.call('POST', `/payroll-runs/${dRun.id}/calculate`, { version: dRun.version }), 'december calculate');
const ann = must(await ADMIN.call('POST', '/announcements', { title: 'Office closed on 31 December', body: 'The office is closed for the year-end break. Payroll for December goes out on the 31st as usual.' }), 'announcement');
must(await ADMIN.call('POST', `/announcements/${ann.id}/publish`, { version: ann.version }), 'publish');

const co = must(await ADMIN.call('GET', '/company'), 'company');
must(await ADMIN.call('PUT', '/company', { ...co, countryCode: 'IN', city: 'Bengaluru' }), 'company details');
for (const step of ['DEPARTMENTS', 'EMPLOYEES', 'ROLES']) await ADMIN.call('POST', `/company/onboarding/steps/${step}/complete`);
must(await ADMIN.call('POST', '/company/onboarding/finish'), 'finish onboarding');
appendFileSync(envPath, `\nDEMO_PASSWORD=${pw}\nDEMO_ADMIN_EMAIL=${mail('riya')}\nDEMO_FINANCE_EMAIL=${emp.Vikram.email}\nDEMO_MANAGER_EMAIL=${emp.Arjun.email}\nDEMO_EMPLOYEE_EMAIL=${emp.Asha.email}\n`);
console.log('demo company Northwind Labs seeded; DEMO_* sign-ins appended to .env');
