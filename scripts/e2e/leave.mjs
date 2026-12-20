import { Session, check, done } from './lib.mjs';
const stamp = Date.now();
const pw = 'Str0ng!Passphrase#' + (stamp % 1000);
const mail = (n) => `${n}.${stamp}@example.test`;
const tokenOf = (url) => url.split('/invite/')[1];

const ADMIN = new Session();
await ADMIN.call('POST', '/auth/register', { fullName: 'Lea Leave', email: mail('lea'), password: pw, companyName: 'Leave Co ' + stamp });
const OTHER = new Session();
await OTHER.call('POST', '/auth/register', { fullName: 'Oli Other', email: mail('oli'), password: pw, companyName: 'Other Leave ' + stamp });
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

const types = (await E.call('GET', '/leave-types')).json.data;
const T = Object.fromEntries(types.map(t => [t.code, t]));
check('employee sees seeded leave types', ['CL', 'SL', 'EL', 'LOP'].every(c => T[c]), types.map(t => t.code));
const bal = async (S, code) => (await S.call('GET', '/me/leave/balances')).json.data.find(b => b.code === code);
const cl0 = await bal(E, 'CL');
const sl0 = await bal(E, 'SL');
const el0 = await bal(E, 'EL');
check('monthly and upfront accruals computed', cl0.available === '12.00' && sl0.available === '12.00' && el0.available === '15.00', [cl0, sl0, el0]);
const again = await bal(E, 'CL');
check('accrual is idempotent', again.available === '12.00', again);

const q = await E.call('POST', '/me/leave/requests/quote', { leaveTypeId: T.CL.id, startDate: '2026-12-25', endDate: '2026-12-28', reason: 'Trip home' });
check('quote skips the weekend', q.status === 200 && q.json.data.days === '2.00' && q.json.data.allowed && q.json.data.balanceAfter === '10.00', q.json);
const r1 = await E.call('POST', '/me/leave/requests', { leaveTypeId: T.CL.id, startDate: '2026-12-28', endDate: '2026-12-30', reason: 'Family visit' });
check('employee requests leave routed to manager', r1.status === 201 && r1.json.data.status === 'PENDING' && r1.json.data.days === '3.00' && r1.json.data.approverEmployeeId === m.id, r1.json);
const cl1 = await bal(E, 'CL');
check('pending leave reserves balance', cl1.available === '9.00' && cl1.reserved === '3.00', cl1);
const dup = await E.call('POST', '/me/leave/requests', { leaveTypeId: T.SL.id, startDate: '2026-12-29', endDate: '2026-12-29', reason: 'Overlap' });
check('overlapping request rejected', dup.status === 422 && dup.json.reason === 'LEAVE_NOT_ALLOWED', dup.json);
const big = await E.call('POST', '/me/leave/requests/quote', { leaveTypeId: T.CL.id, startDate: '2027-01-04', endDate: '2027-02-26', reason: 'Long break' });
check('insufficient balance reported', big.status === 200 && !big.json.data.allowed && big.json.data.problems.some(p => p.includes('balance')), big.json);
const yearCross = await E.call('POST', '/me/leave/requests/quote', { leaveTypeId: T.CL.id, startDate: '2026-12-30', endDate: '2027-01-02', reason: 'New year' });
check('year-crossing request rejected', yearCross.status === 400, yearCross.json);
const selfDecide = await E.call('POST', `/leave-requests/${r1.json.data.id}/approve`, { version: r1.json.data.version });
check('employee cannot decide leave', selfDecide.status === 403, selfDecide.json);

const r2 = await F.call('POST', '/me/leave/requests', { leaveTypeId: T.SL.id, startDate: '2026-12-31', endDate: '2026-12-31', duration: 'HALF_DAY_FIRST', reason: 'Doctor visit' });
check('half-day request without manager goes to HR', r2.status === 201 && r2.json.data.days === '0.50' && r2.json.data.approverEmployeeId == null, r2.json);
const mInbox = (await M.call('GET', '/leave-requests/inbox?status=PENDING')).json.data;
const hInbox = (await ADMIN.call('GET', '/leave-requests/inbox?status=PENDING')).json.data;
check('manager inbox has only their reports', mInbox.some(x => x.id === r1.json.data.id) && !mInbox.some(x => x.id === r2.json.data.id), mInbox);
check('HR inbox has manager-less requests', hInbox.some(x => x.id === r2.json.data.id) && !hInbox.some(x => x.id === r1.json.data.id), hInbox);
const stale = await M.call('POST', `/leave-requests/${r1.json.data.id}/approve`, { version: r1.json.data.version + 5 });
check('stale decision rejected', stale.status === 409 && stale.json.reason === 'STALE_UPDATE', stale.json);
const hrSteal = await ADMIN.call('POST', `/leave-requests/${r1.json.data.id}/approve`, { version: r1.json.data.version });
check('HR cannot decide a manager-routed request', hrSteal.status === 404, hrSteal.json);
const ap = await M.call('POST', `/leave-requests/${r1.json.data.id}/approve`, { version: r1.json.data.version });
check('manager approves', ap.status === 200 && ap.json.data.status === 'APPROVED' && ap.json.data.decidedAt, ap.json);
const cl2 = await bal(E, 'CL');
check('approval consumes balance', cl2.available === '9.00' && cl2.reserved === '0.00' && cl2.consumed === '3.00', cl2);
const att = (await E.call('GET', '/me/attendance?month=2026-12')).json.data.days;
const d16 = att.find(d => d.date === '2026-12-28');
check('approval writes leave attendance', d16?.record?.status === 'ON_LEAVE' && d16.record.source === 'LEAVE', d16);
const twice = await M.call('POST', `/leave-requests/${r1.json.data.id}/reject`, { comment: 'No', version: ap.json.data.version });
check('decided request cannot be decided again', twice.status === 409, twice.json);

const rejNo = await ADMIN.call('POST', `/leave-requests/${r2.json.data.id}/reject`, { version: r2.json.data.version });
check('rejection needs a comment', rejNo.status === 400, rejNo.json);
const rej = await ADMIN.call('POST', `/leave-requests/${r2.json.data.id}/reject`, { comment: 'Please take it next week', version: r2.json.data.version });
const slF = await bal(F, 'SL');
check('rejection releases reserved balance', rej.status === 200 && rej.json.data.status === 'REJECTED' && slF.available === '12.00' && slF.reserved === '0.00', [rej.json, slF]);

const cancel = await E.call('POST', `/me/leave/requests/${r1.json.data.id}/cancel`, { reason: 'Plans changed', version: ap.json.data.version });
const cl3 = await bal(E, 'CL');
const att2 = (await E.call('GET', '/me/attendance?month=2026-12')).json.data.days.find(d => d.date === '2026-12-28');
check('cancelling future approved leave restores balance and attendance', cancel.status === 200 && cancel.json.data.status === 'CANCELLED' && cl3.available === '12.00' && !att2.record, [cancel.json, cl3, att2]);

const lop = await E.call('POST', '/me/leave/requests/quote', { leaveTypeId: T.LOP.id, startDate: '2027-01-04', endDate: '2027-01-08', reason: 'Unpaid break' });
check('loss of pay can go negative', lop.status === 200 && lop.json.data.allowed && lop.json.data.days === '5.00', lop.json);

const adj = await ADMIN.call('POST', `/employees/${e.id}/leave-adjustments`, { leaveTypeId: T.EL.id, year: 2026, days: '2.5', reason: 'Weekend work credit' });
check('HR adjusts balance', adj.status === 200 && adj.json.data.available === '17.50' && adj.json.data.adjusted === '2.50', adj.json);
const zero = await ADMIN.call('POST', `/employees/${e.id}/leave-adjustments`, { leaveTypeId: T.EL.id, year: 2026, days: '0', reason: 'Nothing' });
check('zero adjustment rejected', zero.status === 400, zero.json);
const ledger = await E.call('GET', '/me/leave/ledger');
check('ledger shows every movement', ledger.status === 200 && ['ACCRUAL', 'RESERVE', 'RELEASE', 'CONSUME', 'REVERSAL', 'ADJUSTMENT'].every(t => ledger.json.data.some(x => x.entryType === t)), ledger.json?.data?.map(x => x.entryType));

const peek = await E.call('GET', `/employees/${m.id}/leave-balances`);
check('employee cannot read other balances', peek.status === 403, peek.json);
const cross = await OTHER.call('GET', `/employees/${e.id}/leave-balances`);
const crossReq = await OTHER.call('POST', `/leave-requests/${r1.json.data.id}/admin-cancel`, { reason: 'x', version: 0 });
check('other company cannot see balances or requests', cross.status === 404 && crossReq.status === 404, [cross.json, crossReq.json]);
const team = await M.call('GET', '/team/leave?from=2026-12-01&to=2026-12-31');
check('manager sees team leave', team.status === 200 && team.json.data.some(x => x.employeeId === e.id) && !team.json.data.some(x => x.employeeId === f.id), team.json);
const teamOut = await M.call('GET', `/team/leave?from=2026-12-01&to=2026-12-31&employeeId=${f.id}`);
check('manager cannot see outside team', teamOut.status === 404, teamOut.json);

const nt = await ADMIN.call('POST', '/leave-types', { code: 'wfh', name: 'Comp Off', paid: true, requiresApproval: false, color: '#123456' });
check('HR creates leave type', nt.status === 201 && nt.json.data.code === 'WFH' && nt.json.data.currentPolicy == null, nt.json);
const badDraft = await ADMIN.call('POST', `/leave-types/${nt.json.data.id}/policies`, { effectiveFrom: '2026-01-01', accrual: 'MONTHLY' });
check('accrual without entitlement rejected', badDraft.status === 400, badDraft.json);
const draft = await ADMIN.call('POST', `/leave-types/${nt.json.data.id}/policies`, { effectiveFrom: '2026-01-01', accrual: 'ANNUAL_UPFRONT', entitlementDays: '4' });
const act = await ADMIN.call('POST', `/leave-policies/${draft.json.data.id}/activate`, { version: draft.json.data.version });
check('policy draft activates', draft.status === 201 && act.status === 200 && act.json.data.status === 'ACTIVE', [draft.json, act.json]);
const editActive = await ADMIN.call('PUT', `/leave-policies/${draft.json.data.id}`, { effectiveFrom: '2026-01-01', accrual: 'ANNUAL_UPFRONT', entitlementDays: '9', version: act.json.data.version });
check('active policy is immutable', editActive.status === 409, editActive.json);
const early = await ADMIN.call('POST', `/leave-types/${nt.json.data.id}/policies`, { effectiveFrom: '2025-06-01', accrual: 'ANNUAL_UPFRONT', entitlementDays: '5' });
const earlyAct = await ADMIN.call('POST', `/leave-policies/${early.json.data.id}/activate`, { version: early.json.data.version });
check('new policy must start after the current one', earlyAct.status === 422 && earlyAct.json.reason === 'POLICY_EFFECTIVE_DATE', earlyAct.json);
const disc = await ADMIN.call('DELETE', `/leave-policies/${early.json.data.id}?version=${early.json.data.version}`);
check('draft discarded', disc.status === 200, disc.json);
const auto = await E.call('POST', '/me/leave/requests', { leaveTypeId: nt.json.data.id, startDate: '2026-12-23', endDate: '2026-12-23', reason: 'Comp off for release' });
check('type without approval is approved immediately', auto.status === 201 && auto.json.data.status === 'APPROVED', auto.json);
const empCreate = await E.call('POST', '/leave-types', { code: 'XX', name: 'Nope', paid: true });
check('employee cannot manage leave types', empCreate.status === 403, empCreate.json);
const ci = await F.call('POST', '/me/attendance/check-in');
const today = ci.json.data.workDate;
const onWorked = await F.call('POST', '/me/leave/requests/quote', { leaveTypeId: T.CL.id, startDate: today, endDate: today, reason: 'Afternoon off' });
check('leave on a day with recorded attendance is refused', ci.status === 200 && !onWorked.json.data.allowed && onWorked.json.data.problems.some(p => p.includes('correction')), onWorked.json);
const backdated = await ADMIN.call('POST', `/leave-types/${nt.json.data.id}/policies`, { effectiveFrom: '2026-06-01', accrual: 'ANNUAL_UPFRONT', entitlementDays: '6' });
const backAct = await ADMIN.call('POST', `/leave-policies/${backdated.json.data.id}/activate`, { version: backdated.json.data.version });
check('backdated policy activation refused', backAct.status === 422 && backAct.json.reason === 'POLICY_EFFECTIVE_DATE' && backAct.json.message.includes('2026-12-01'), backAct.json);
const half = { leaveTypeId: T.SL.id, startDate: '2026-12-29', endDate: '2026-12-29', duration: 'HALF_DAY_SECOND', reason: 'Same half twice' };
const race = await Promise.all([F.call('POST', '/me/leave/requests', half), F.call('POST', '/me/leave/requests', half), F.call('POST', '/me/leave/requests', half)]);
check('concurrent duplicate requests are serialized', race.filter(x => x.status === 201).length === 1 && race.filter(x => x.status === 422).length === 2, race.map(x => x.status));
done();
