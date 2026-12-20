import { Session, check, done } from './lib.mjs';
const stamp = Date.now();
const pw = 'Str0ng!Passphrase#' + (stamp % 1000);
const mail = (n) => `${n}.${stamp}@example.test`;
const tokenOf = (url) => url.split('/invite/')[1];

const ADMIN = new Session();
await ADMIN.call('POST', '/auth/register', { fullName: 'Ada Attend', email: mail('ada'), password: pw, companyName: 'Attend Co ' + stamp });
const OTHER = new Session();
await OTHER.call('POST', '/auth/register', { fullName: 'Oli Other', email: mail('oli'), password: pw, companyName: 'Other Attend ' + stamp });
for (const S of [ADMIN, OTHER]) {
  const me = (await S.call('GET', '/memberships')).json.data[0];
  await S.call('PUT', `/memberships/${me.id}/roles`, { roleCodes: ['COMPANY_ADMIN', 'HR', 'PAYROLL_ADMIN'], version: me.version });
  await S.call('POST', '/auth/refresh');
}
const base = { employmentType: 'FULL_TIME', hireDate: '2026-01-05' };
const m = (await ADMIN.call('POST', '/employees', { ...base, firstName: 'Mia', lastName: 'Manager', email: mail('mia') })).json.data;
const e = (await ADMIN.call('POST', '/employees', { ...base, firstName: 'Eli', lastName: 'Emp', email: mail('eli'), reportingManagerId: m.id })).json.data;
const f = (await ADMIN.call('POST', '/employees', { ...base, firstName: 'Fay', lastName: 'Free', email: mail('fay') })).json.data;
const join = async (emp, roles, name) => {
  const inv = await ADMIN.call('POST', '/invitations', { email: emp.email, roleCodes: roles, employeeId: emp.id });
  const S = new Session();
  await S.call('POST', '/invitations/accept', { token: tokenOf(inv.json.data.inviteUrl), fullName: name, password: pw });
  return S;
};
const M = await join(m, ['EMPLOYEE', 'MANAGER'], 'Mia Manager');
const E = await join(e, ['EMPLOYEE'], 'Eli Emp');
const F = await join(f, ['EMPLOYEE'], 'Fay Free');

const ci = await E.call('POST', '/me/attendance/check-in');
check('employee checks in', ci.status === 200 && ci.json.data.status === 'PRESENT' && ci.json.data.source === 'WEB' && ci.json.data.clockInAt, ci.json);
const ci2 = await E.call('POST', '/me/attendance/check-in');
check('second check-in rejected', ci2.status === 409 && ci2.json.reason === 'ALREADY_CHECKED_IN', ci2.json);
const co = await E.call('POST', '/me/attendance/check-out');
check('employee checks out', co.status === 200 && co.json.data.clockOutAt && co.json.data.workedMinutes >= 0, co.json);
const co2 = await E.call('POST', '/me/attendance/check-out');
check('second check-out rejected', co2.status === 409, co2.json);
const fco = await F.call('POST', '/me/attendance/check-out');
check('check-out without check-in rejected', fco.status === 409 && fco.json.reason === 'NOT_CHECKED_IN', fco.json);
const mine = await E.call('GET', '/me/attendance');
check('month view lists every day', mine.status === 200 && mine.json.data.days.length >= 28 && mine.json.data.totals.present >= 1 && mine.json.data.scheduleName, mine.json?.data?.totals);
const dec = await E.call('GET', '/me/attendance?month=2026-12');
const sat = dec.json.data.days.find(d => d.date === '2026-12-05');
const tue = dec.json.data.days.find(d => d.date === '2026-12-01');
check('weekends are not scheduled', sat && !sat.scheduled && tue.scheduled && tue.expectedMinutes === 480, [sat, tue]);

const man = await ADMIN.call('PUT', '/attendance', { employeeId: e.id, workDate: '2026-12-01', status: 'PRESENT', clockInAt: '2026-12-01T09:00:00+05:30', clockOutAt: '2026-12-01T19:00:00+05:30' });
check('HR records day with overtime', man.status === 200 && man.json.data.workedMinutes === 600 && man.json.data.overtimeMinutes === 120 && man.json.data.source === 'MANUAL', man.json);
const noVer = await ADMIN.call('PUT', '/attendance', { employeeId: e.id, workDate: '2026-12-01', status: 'ABSENT' });
check('update without version rejected', noVer.status === 409, noVer.json);
const absClk = await ADMIN.call('PUT', '/attendance', { employeeId: e.id, workDate: '2026-12-01', status: 'ABSENT', clockInAt: '2026-12-01T09:00:00+05:30', version: man.json.data.version });
check('absent day cannot have clock times', absClk.status === 400, absClk.json);
const abs = await ADMIN.call('PUT', '/attendance', { employeeId: e.id, workDate: '2026-12-01', status: 'ABSENT', version: man.json.data.version });
check('HR marks absent', abs.status === 200 && abs.json.data.status === 'ABSENT' && abs.json.data.workedMinutes === 0, abs.json);
const future = await ADMIN.call('PUT', '/attendance', { employeeId: e.id, workDate: '2027-06-01', status: 'PRESENT' });
const preHire = await ADMIN.call('PUT', '/attendance', { employeeId: e.id, workDate: '2025-12-01', status: 'PRESENT' });
const wrongDay = await ADMIN.call('PUT', '/attendance', { employeeId: e.id, workDate: '2026-12-02', status: 'PRESENT', clockInAt: '2026-12-03T09:00:00+05:30' });
check('future, pre-hire and mismatched dates rejected', future.status === 400 && preHire.status === 400 && wrongDay.status === 400, [future.json, preHire.json, wrongDay.json]);
const list = await ADMIN.call('GET', '/attendance?from=2026-12-01&to=2026-12-31');
check('HR lists company attendance', list.status === 200 && list.json.data.some(r => r.employeeId === e.id), list.json);
const wide = await ADMIN.call('GET', '/attendance?from=2026-01-01&to=2026-12-31');
check('list range is capped', wide.status === 400, wide.json);
const eList = await E.call('GET', '/attendance?from=2026-12-01&to=2026-12-31');
check('employee cannot list company attendance', eList.status === 403, eList.json);

await ADMIN.call('PUT', '/attendance', { employeeId: f.id, workDate: '2026-12-01', status: 'PRESENT' });
const team = await M.call('GET', '/team/attendance?from=2026-12-01&to=2026-12-31');
check('manager sees only team', team.status === 200 && team.json.data.length > 0 && team.json.data.every(r => r.employeeId === e.id), team.json);
const notTeam = await M.call('GET', `/team/attendance/${f.id}/month?month=2026-12`);
check('manager cannot see non-report', notTeam.status === 404, notTeam.json);

const cr = await E.call('POST', '/me/attendance/corrections', { workDate: '2026-12-02', requestedStatus: 'PRESENT', clockInAt: '2026-12-02T09:30:00+05:30', clockOutAt: '2026-12-02T18:00:00+05:30', reason: 'Forgot to check in' });
check('correction routed to manager', cr.status === 201 && cr.json.data.approverEmployeeId === m.id && cr.json.data.status === 'PENDING', cr.json);
const crDup = await E.call('POST', '/me/attendance/corrections', { workDate: '2026-12-02', requestedStatus: 'PRESENT', reason: 'Second request' });
check('one pending request per day', crDup.status === 409, crDup.json);
const crFut = await E.call('POST', '/me/attendance/corrections', { workDate: '2027-01-04', requestedStatus: 'PRESENT', reason: 'Future day' });
check('future correction rejected', crFut.status === 400, crFut.json);
const eInbox = await E.call('GET', '/attendance-corrections');
check('employee has no decision inbox', eInbox.status === 403, eInbox.json);
const mInbox = await M.call('GET', '/attendance-corrections?status=PENDING');
check('manager inbox has team request', mInbox.status === 200 && mInbox.json.data.some(c => c.id === cr.json.data.id), mInbox.json);
const staleAp = await M.call('POST', `/attendance-corrections/${cr.json.data.id}/approve`, { version: cr.json.data.version + 5 });
check('stale decision rejected', staleAp.status === 409, staleAp.json);
const ap = await M.call('POST', `/attendance-corrections/${cr.json.data.id}/approve`, { comment: 'ok', version: cr.json.data.version });
check('manager approves correction', ap.status === 200 && ap.json.data.status === 'APPROVED', ap.json);
const applied = await ADMIN.call('GET', `/attendance?from=2026-12-02&to=2026-12-02&employeeId=${e.id}`);
check('approval applied to attendance', applied.json.data[0]?.source === 'CORRECTION' && applied.json.data[0].workedMinutes === 510, applied.json);
const again = await M.call('POST', `/attendance-corrections/${cr.json.data.id}/reject`, { comment: 'no', version: ap.json.data.version });
check('decided request is final', again.status === 409, again.json);

const fr = await F.call('POST', '/me/attendance/corrections', { workDate: '2026-12-03', requestedStatus: 'HALF_DAY', reason: 'Left early for appointment' });
check('no manager routes to HR', fr.status === 201 && fr.json.data.approverEmployeeId == null, fr.json);
const mTry = await M.call('POST', `/attendance-corrections/${fr.json.data.id}/approve`, { version: fr.json.data.version });
check('manager cannot decide non-team request', mTry.status === 404, mTry.json);
const hrInbox = await ADMIN.call('GET', '/attendance-corrections?status=PENDING');
check('HR inbox has unrouted request only', hrInbox.json.data.some(c => c.id === fr.json.data.id) && !hrInbox.json.data.some(c => c.employeeId === e.id), hrInbox.json);
const rejNoComment = await ADMIN.call('POST', `/attendance-corrections/${fr.json.data.id}/reject`, { version: fr.json.data.version });
check('rejection needs comment', rejNoComment.status === 400, rejNoComment.json);
const rej = await ADMIN.call('POST', `/attendance-corrections/${fr.json.data.id}/reject`, { comment: 'Not supported by records', version: fr.json.data.version });
check('HR rejects', rej.status === 200 && rej.json.data.status === 'REJECTED' && rej.json.data.decisionComment === 'Not supported by records', rej.json);

const orig = await E.call('POST', '/me/attendance/corrections', { workDate: '2026-12-01', requestedStatus: 'PRESENT', reason: 'I was in office' });
check('original values captured', orig.status === 201 && orig.json.data.originalValues?.status === 'ABSENT', orig.json);
const cancel = await E.call('POST', `/me/attendance/corrections/${orig.json.data.id}/cancel`, { version: orig.json.data.version });
check('employee cancels own request', cancel.status === 200 && cancel.json.data.status === 'CANCELLED', cancel.json);
const mOwn = await M.call('POST', '/me/attendance/corrections', { workDate: '2026-12-02', requestedStatus: 'PRESENT', reason: 'Manager own day' });
const mSelf = await M.call('POST', `/attendance-corrections/${mOwn.json.data.id}/approve`, { version: mOwn.json.data.version });
check('no self approval', mOwn.status === 201 && mSelf.status === 403 && mSelf.json.reason === 'SELF_APPROVAL', [mOwn.json, mSelf.json]);
const mine2 = await E.call('GET', '/me/attendance/corrections');
check('employee lists own requests', mine2.status === 200 && mine2.json.data.length === 2 && mine2.json.data.every(c => c.employeeId === e.id), mine2.json);

const tpl = await ADMIN.raw('/attendance/import/template');
check('attendance template', tpl.status === 200 && new TextDecoder().decode(tpl.bytes).startsWith('employee_code,work_date,status'), tpl.status);
const csv = ['employee_code,work_date,status,clock_in,clock_out,note',
  `${e.employeeCode},2026-12-04,PRESENT,09:00,18:00,`,
  `${f.employeeCode},04/12/2026,absent,,,sick`,
  `NOPE-1,2026-12-04,PRESENT,,,`,
  `${e.employeeCode},2026-12-04,ABSENT,,,`,
  `${e.employeeCode},2027-03-01,PRESENT,,,`,
  `${f.employeeCode},2026-12-07,PRESENT,25:99,,`].join('\n');
const pv = await ADMIN.upload('/attendance/import/preview', 'att.csv', csv);
check('import preview validates rows', pv.status === 200 && pv.json.data.receivedCount === 6 && pv.json.data.validCount === 2 && pv.json.data.appliedCount == null, pv.json?.data && pv.json.data.rows.map(r => [r.rowNumber, r.errors]));
const strict = await ADMIN.upload('/attendance/import/confirm', 'att.csv', csv);
check('confirm blocked by errors', strict.status === 422, strict.json);
const okImp = await ADMIN.upload('/attendance/import/confirm?skipInvalid=true', 'att.csv', csv);
check('confirm applies valid rows', okImp.status === 200 && okImp.json.data.appliedCount === 2, okImp.json);
const imported = await ADMIN.call('GET', `/attendance?from=2026-12-04&to=2026-12-04&employeeId=${e.id}`);
check('imported record stored', imported.json.data[0]?.source === 'IMPORT' && imported.json.data[0].workedMinutes === 540, imported.json);

const del = await ADMIN.call('DELETE', `/attendance/${imported.json.data[0].id}?version=${imported.json.data[0].version}`);
check('HR deletes record', del.status === 200, del.json);
const xMonth = await OTHER.call('GET', `/attendance/employees/${e.id}/month?month=2026-12`);
const xPut = await OTHER.call('PUT', '/attendance', { employeeId: e.id, workDate: '2026-12-08', status: 'PRESENT' });
const xDecide = await OTHER.call('POST', `/attendance-corrections/${mOwn.json.data.id}/approve`, { version: mOwn.json.data.version });
check('other tenant isolated', xMonth.status === 404 && xPut.status === 404 && xDecide.status === 404, [xMonth.json, xPut.json, xDecide.json]);
const hrEmp = (await ADMIN.call('POST', '/employees', { ...base, firstName: 'Ada', lastName: 'Attend', email: mail('ada') })).json.data;
const adaM = (await ADMIN.call('GET', '/memberships')).json.data.find(x => x.email === mail('ada'));
await ADMIN.call('PUT', `/memberships/${adaM.id}/employee`, { employeeId: hrEmp.id, version: adaM.version });
await ADMIN.call('POST', '/auth/refresh');
const selfEdit = await ADMIN.call('PUT', '/attendance', { employeeId: hrEmp.id, workDate: '2026-12-01', status: 'PRESENT' });
check('HR cannot edit own attendance', selfEdit.status === 403 && selfEdit.json.reason === 'SELF_ACTION_FORBIDDEN', selfEdit.json);
const selfCsv = `employee_code,work_date,status\n${hrEmp.employeeCode},2026-12-01,PRESENT\n${e.employeeCode},2026-12-02,ABSENT\n`;
const selfPv = await ADMIN.upload('/attendance/import/preview', 'self.csv', selfCsv);
check('import blocks own rows and correction days', selfPv.status === 200 && selfPv.json.data.validCount === 0 && selfPv.json.data.rows[0].errors[0].field === 'employee_code' && selfPv.json.data.rows[1].errors.some(x => x.message.includes('correction')), selfPv.json?.data?.rows);
const zoned = (await ADMIN.call('POST', '/work-schedules', { name: 'New York', timezone: 'America/New_York', workingDays: ['MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY'], expectedMinutes: 480 })).json.data;
const beforeZone = (await ADMIN.call('GET', '/attendance?from=2026-12-01&to=2026-12-31')).json.data[0];
await ADMIN.call('POST', `/work-schedules/${zoned.id}/make-default`);
const afterZone = (await ADMIN.call('GET', '/attendance?from=2026-12-01&to=2026-12-31')).json.data.find(x => x.id === beforeZone.id);
check('records carry the time zone of their schedule', beforeZone.timezone !== 'America/New_York' && afterZone.timezone === 'America/New_York', [beforeZone.timezone, afterZone.timezone]);
const teamForbidden = await ADMIN.call('GET', '/employees?team=true');
check('team listing needs team access', teamForbidden.status === 403, teamForbidden.json);
done();
