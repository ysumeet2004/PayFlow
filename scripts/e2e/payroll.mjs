import { Session, check, done } from './lib.mjs';
const stamp = Date.now();
const pw = 'Str0ng!Passphrase#' + (stamp % 1000);
const mail = (n) => `${n}.${stamp}@example.test`;
const tokenOf = (url) => url.split('/invite/')[1];
const num = (v) => Number(v);

const ADMIN = new Session();
await ADMIN.call('POST', '/auth/register', { fullName: 'Pam Payroll', email: mail('pam'), password: pw, companyName: 'Payroll Co ' + stamp });
const OTHER = new Session();
await OTHER.call('POST', '/auth/register', { fullName: 'Oli Other', email: mail('oli'), password: pw, companyName: 'Other Payroll ' + stamp });
for (const S of [ADMIN, OTHER]) {
  const me = (await S.call('GET', '/memberships')).json.data[0];
  await S.call('PUT', `/memberships/${me.id}/roles`, { roleCodes: ['COMPANY_ADMIN', 'HR', 'PAYROLL_ADMIN'], version: me.version });
  await S.call('POST', '/auth/refresh');
}
const invite = async (body, name) => {
  const inv = await ADMIN.call('POST', '/invitations', body);
  const S = new Session();
  await S.call('POST', '/invitations/accept', { token: tokenOf(inv.json.data.inviteUrl), fullName: name, password: pw });
  return S;
};
const FIN = await invite({ email: mail('fin'), fullName: 'Fin Ance', roleCodes: ['FINANCE'] }, 'Fin Ance');
const PA2 = await invite({ email: mail('pat'), fullName: 'Pat Second', roleCodes: ['PAYROLL_ADMIN'] }, 'Pat Second');

const ps = (await ADMIN.call('GET', '/payroll-settings')).json.data;
const act = await ADMIN.call('POST', '/payroll-settings/draft/activate', { version: ps.draft.version });
check('payroll settings activated', act.status === 200 && act.json.data.active.prorationBasis === 'CALENDAR_DAYS', act.json);

const mk = async (first, hireDate) => (await ADMIN.call('POST', '/employees', { employmentType: 'FULL_TIME', hireDate, firstName: first, lastName: 'Test', email: mail(first.toLowerCase()) })).json.data;
const a = await mk('Ava', '2026-01-05');
const b = await mk('Ben', '2026-12-10');
const c = await mk('Cal', '2026-01-05');
const sa = await ADMIN.call('POST', `/employees/${a.id}/salary`, { annualCtc: '1200000', effectiveFrom: '2026-04-01', reason: 'JOINING' });
const sb = await ADMIN.call('POST', `/employees/${b.id}/salary`, { annualCtc: '600000', effectiveFrom: '2026-12-10', reason: 'JOINING' });
check('salaries assigned', sa.status === 201 && sb.status === 201, [sa.json, sb.json]);
const absent = await ADMIN.call('PUT', '/attendance', { employeeId: a.id, workDate: '2026-12-01', status: 'ABSENT' });
check('absence recorded', absent.status === 200, absent.json);

const per = await ADMIN.call('POST', '/payroll-periods', { code: '2026-12' });
check('period created with cutoff and pay date', per.status === 201 && per.json.data.status === 'OPEN' && per.json.data.periodStart === '2026-12-01'
  && per.json.data.periodEnd === '2026-12-31' && per.json.data.paymentDate === '2026-12-31', per.json);
const P = per.json.data;
const dupP = await ADMIN.call('POST', '/payroll-periods', { code: '2026-12' });
check('duplicate period rejected', dupP.status === 409, dupP.json);
const noSettings = await ADMIN.call('POST', '/payroll-periods', { code: '2026-10' });
check('period without settings rejected', noSettings.status === 422 && noSettings.json.reason === 'PAYROLL_SETTINGS_MISSING', noSettings.json);
const ready = await ADMIN.call('GET', `/payroll-periods/${P.id}/readiness`);
check('readiness counts missing salary', ready.status === 200 && ready.json.data.eligibleEmployees === 3 && ready.json.data.missingSalary === 1, ready.json);

const bonus = await ADMIN.call('POST', `/payroll-periods/${P.id}/inputs`, { employeeId: a.id, inputType: 'BONUS', label: 'Year-end bonus', amount: '5000' });
check('bonus input added', bonus.status === 201 && bonus.json.data.status === 'PENDING', bonus.json);
const selfApprove = await ADMIN.call('POST', `/payroll-inputs/${bonus.json.data.id}/approve`, { version: bonus.json.data.version });
check('creator cannot approve own input', selfApprove.status === 403 && selfApprove.json.reason === 'SELF_APPROVAL', selfApprove.json);
const okBonus = await PA2.call('POST', `/payroll-inputs/${bonus.json.data.id}/approve`, { version: bonus.json.data.version });
check('second payroll admin approves input', okBonus.status === 200 && okBonus.json.data.status === 'APPROVED', okBonus.json);
const tooMuchOt = await ADMIN.call('POST', `/payroll-periods/${P.id}/inputs`, { employeeId: a.id, inputType: 'OVERTIME_HOURS', label: 'OT', amount: '500' });
check('overtime hours capped', tooMuchOt.status === 400, tooMuchOt.json);
const finInput = await FIN.call('POST', `/payroll-periods/${P.id}/inputs`, { employeeId: a.id, inputType: 'BONUS', label: 'Nope', amount: '1' });
check('finance cannot add inputs', finInput.status === 403, finInput.json);

const run = await ADMIN.call('POST', `/payroll-periods/${P.id}/runs`, {});
check('run created as draft', run.status === 201 && run.json.data.status === 'DRAFT' && run.json.data.calculationVersion === 0, run.json);
const R = run.json.data;
const run2 = await ADMIN.call('POST', `/payroll-periods/${P.id}/runs`, {});
check('second regular run rejected', run2.status === 409 && run2.json.reason === 'RUN_EXISTS', run2.json);
let calc = await ADMIN.call('POST', `/payroll-runs/${R.id}/calculate`, { version: R.version });
check('calculation finds the missing salary', calc.status === 200 && calc.json.data.status === 'CALCULATED' && calc.json.data.employeeCount === 2
  && calc.json.data.blockingExceptionCount === 1, calc.json);
const lockedP = (await ADMIN.call('GET', `/payroll-periods/${P.id}`)).json.data;
check('calculation locks the period', lockedP.status === 'LOCKED', lockedP);
const lockedAtt = await ADMIN.call('PUT', '/attendance', { employeeId: a.id, workDate: '2026-12-02', status: 'ABSENT' });
check('attendance frozen while locked', lockedAtt.status === 409 && lockedAtt.json.reason === 'PERIOD_LOCKED', lockedAtt.json);
const lockedInput = await ADMIN.call('POST', `/payroll-periods/${P.id}/inputs`, { employeeId: a.id, inputType: 'BONUS', label: 'Late', amount: '10' });
check('inputs frozen while locked', lockedInput.status === 409, lockedInput.json);
const ex1 = (await ADMIN.call('GET', `/payroll-runs/${R.id}/exceptions`)).json.data;
check('blocking exception names the employee', ex1.some(x => x.severity === 'BLOCKING' && x.code === 'NO_SALARY_ASSIGNMENT' && x.employeeId === c.id), ex1);
const blocked = await ADMIN.call('POST', `/payroll-runs/${R.id}/submit`, { version: calc.json.data.version });
check('submit blocked by blocking exception', blocked.status === 422 && blocked.json.reason === 'BLOCKING_EXCEPTIONS', blocked.json);
const ackBlocking = await ADMIN.call('POST', `/payroll-exceptions/${ex1.find(x => x.severity === 'BLOCKING').id}/acknowledge`, { note: 'ignore', version: 0 });
check('blocking exception cannot be acknowledged', ackBlocking.status === 422, ackBlocking.json);

const unlock = await ADMIN.call('POST', `/payroll-periods/${P.id}/unlock`, { version: lockedP.version });
check('period unlocked for a fix', unlock.status === 200 && unlock.json.data.status === 'OPEN', unlock.json);
const scc = await ADMIN.call('POST', `/employees/${c.id}/salary`, { annualCtc: '480000', effectiveFrom: '2026-12-01', reason: 'JOINING' });
check('missing salary fixed', scc.status === 201, scc.json);
const staleSubmit = await ADMIN.call('POST', `/payroll-runs/${R.id}/submit`, { version: calc.json.data.version });
check('submit after unlock needs recalculation', staleSubmit.status === 422 || staleSubmit.status === 409, staleSubmit.json);
calc = await ADMIN.call('POST', `/payroll-runs/${R.id}/calculate`, { version: calc.json.data.version });
check('recalculation increments version', calc.status === 200 && calc.json.data.calculationVersion === 2 && calc.json.data.blockingExceptionCount === 0
  && calc.json.data.employeeCount === 3, calc.json);

const resA = (await ADMIN.call('GET', `/payroll-runs/${R.id}/results/${a.id}`)).json.data;
const basic = resA.lines.find(l => l.componentCode === 'BASIC');
const bonusLine = resA.lines.find(l => l.componentCode === 'BONUS');
check('absence prorates basic by calendar days', resA.summary.denominatorDays === '31.00' && resA.summary.lopDays === '1.00' && resA.summary.payableDays === '30.00'
  && Math.abs(num(basic.amount) - num(basic.fullAmount) * 30 / 31) < 0.01 && basic.formula.includes('× 30/31'), [resA.summary, basic]);
check('bonus paid as a separate line', bonusLine && bonusLine.amount === '5000.00', resA.lines);
check('net equals gross minus deductions', Math.abs(num(resA.summary.netPay) - (num(resA.summary.grossPay) - num(resA.summary.totalDeductions) + num(resA.summary.roundingAdjustment))) < 0.001, resA.summary);
check('snapshot keeps the calculation trace', resA.snapshot.employee.code === a.employeeCode && resA.snapshot.days.lop === '1.00' && resA.snapshot.lines.length === resA.lines.length
  && resA.snapshot.settings.prorationBasis === 'CALENDAR_DAYS', resA.snapshot);
const resB = (await ADMIN.call('GET', `/payroll-runs/${R.id}/results/${b.id}`)).json.data;
check('joiner prorated from hire date', resB.summary.employedDays === '22.00' && resB.exceptions.some(x => x.code === 'JOINER'), resB.summary);
const results = (await ADMIN.call('GET', `/payroll-runs/${R.id}/results`)).json.data;
const runNow = calc.json.data;
const totalNet = results.reduce((s, r) => s + num(r.netPay), 0);
check('run totals match results', results.length === 3 && Math.abs(totalNet - num(runNow.totalNet)) < 0.001, [runNow.totalNet, totalNet]);

let warnings = (await ADMIN.call('GET', `/payroll-runs/${R.id}/exceptions`)).json.data.filter(x => x.status === 'OPEN');
check('warnings raised for unverified bank accounts', warnings.filter(x => x.code === 'BANK_NOT_VERIFIED').length === 3, warnings.map(x => x.code));
const unacked = await ADMIN.call('POST', `/payroll-runs/${R.id}/submit`, { version: runNow.version });
check('submit needs acknowledged warnings', unacked.status === 422 && unacked.json.reason === 'WARNINGS_NOT_ACKNOWLEDGED', unacked.json);
const noNote = await ADMIN.call('POST', `/payroll-exceptions/${warnings[0].id}/acknowledge`, { note: ' ', version: warnings[0].version });
check('acknowledgement needs a note', noNote.status === 400, noNote.json);
const ackAll = async () => {
  const open = (await ADMIN.call('GET', `/payroll-runs/${R.id}/exceptions`)).json.data.filter(x => x.status === 'OPEN');
  for (const w of open) await ADMIN.call('POST', `/payroll-exceptions/${w.id}/acknowledge`, { note: 'Reviewed with HR', version: w.version });
  return (await ADMIN.call('GET', `/payroll-runs/${R.id}`)).json.data;
};
let r = await ackAll();
check('warnings acknowledged', r.openWarningCount === 0, r);

const bankA = await ADMIN.call('POST', `/employees/${a.id}/bank-accounts`, { accountHolderName: 'Ava Test', accountNumber: '123456789012', bankCode: 'HDFC0001234', bankName: 'HDFC Bank' });
const stale = await ADMIN.call('POST', `/payroll-runs/${R.id}/submit`, { version: r.version });
check('employee change after calculation makes the run stale', bankA.status === 201 && stale.status === 409 && stale.json.reason === 'RUN_STALE', [bankA.status, stale.json]);
calc = await ADMIN.call('POST', `/payroll-runs/${R.id}/calculate`, { version: r.version });
r = await ackAll();
const sub = await ADMIN.call('POST', `/payroll-runs/${R.id}/submit`, { version: r.version });
check('run submitted', sub.status === 200 && sub.json.data.status === 'SUBMITTED' && sub.json.data.calculationVersion === 3, sub.json);
const recalcSubmitted = await ADMIN.call('POST', `/payroll-runs/${R.id}/calculate`, { version: sub.json.data.version });
check('submitted run cannot be recalculated', recalcSubmitted.status === 409, recalcSubmitted.json);
const adminApprove = await ADMIN.call('POST', `/payroll-runs/${R.id}/approve`, { version: sub.json.data.version });
check('payroll admin cannot approve', adminApprove.status === 403, adminApprove.json);
const rejNo = await FIN.call('POST', `/payroll-runs/${R.id}/reject`, { version: sub.json.data.version });
check('rejection needs a comment', rejNo.status === 400, rejNo.json);
const rej = await FIN.call('POST', `/payroll-runs/${R.id}/reject`, { comment: 'Please double-check the bonus', version: sub.json.data.version });
check('finance rejects', rej.status === 200 && rej.json.data.status === 'REJECTED', rej.json);
calc = await ADMIN.call('POST', `/payroll-runs/${R.id}/calculate`, { version: rej.json.data.version });
check('rejected run recalculated', calc.status === 200 && calc.json.data.status === 'CALCULATED' && calc.json.data.calculationVersion === 4, calc.json);
r = await ackAll();
const sub2 = await ADMIN.call('POST', `/payroll-runs/${R.id}/submit`, { version: r.version });
const wd = await ADMIN.call('POST', `/payroll-runs/${R.id}/withdraw`, { version: sub2.json.data.version });
check('submitted run withdrawn', wd.status === 200 && wd.json.data.status === 'CALCULATED', wd.json);
const sub3 = await ADMIN.call('POST', `/payroll-runs/${R.id}/submit`, { version: wd.json.data.version });
const staleApprove = await FIN.call('POST', `/payroll-runs/${R.id}/approve`, { version: sub3.json.data.version - 1 });
check('stale approval rejected', staleApprove.status === 409 && staleApprove.json.reason === 'STALE_UPDATE', staleApprove.json);
const ap = await FIN.call('POST', `/payroll-runs/${R.id}/approve`, { version: sub3.json.data.version });
check('finance approves', ap.status === 200 && ap.json.data.status === 'APPROVED' && ap.json.data.approvedAt, ap.json);
const finFinal = await FIN.call('POST', `/payroll-runs/${R.id}/void`, { reason: 'x', version: ap.json.data.version });
check('approved run cannot be voided', finFinal.status === 403 || finFinal.status === 409, finFinal.json);
const fin = await ADMIN.call('POST', `/payroll-runs/${R.id}/finalize`, { version: ap.json.data.version });
check('run finalized', fin.status === 200 && fin.json.data.status === 'FINALIZED' && fin.json.data.finalizedAt, fin.json);
const finalP = (await ADMIN.call('GET', `/payroll-periods/${P.id}`)).json.data;
check('period finalized with the run', finalP.status === 'FINALIZED' && finalP.latestRunStatus === 'FINALIZED', finalP);
const again = await ADMIN.call('POST', `/payroll-runs/${R.id}/calculate`, { version: fin.json.data.version });
check('finalized run is immutable', again.status === 409, again.json);
const unlockFinal = await ADMIN.call('POST', `/payroll-periods/${P.id}/unlock`, { version: finalP.version });
check('finalized period cannot be unlocked', unlockFinal.status === 409, unlockFinal.json);
const assignments = (await ADMIN.call('GET', `/employees/${c.id}/salary`)).json.data;
const removeFinal = await ADMIN.call('DELETE', `/employees/${c.id}/salary/${assignments[0].id}?version=${assignments[0].version}`);
check('salary used by a finalized run cannot be removed', removeFinal.status === 409 || removeFinal.status === 422, removeFinal.json);

const slips = await ADMIN.call('GET', `/payroll-runs/${R.id}/payslips`);
check('payslips generated and published at finalization', slips.status === 200 && slips.json.data.length === 3 && slips.json.data.every(p => p.status === 'PUBLISHED' && p.versionNo === 1), slips.json);
const slipA = slips.json.data.find(p => p.employeeId === a.id);
const slipB = slips.json.data.find(p => p.employeeId === b.id);
const pdf = await ADMIN.raw(`/payslips/${slipA.id}/download`);
const head = String.fromCharCode(...pdf.bytes.slice(0, 5));
check('payslip downloads as a PDF attachment', pdf.status === 200 && head === '%PDF-' && pdf.headers.get('content-type') === 'application/pdf'
  && pdf.headers.get('content-disposition').startsWith('attachment') && pdf.headers.get('content-disposition').includes('payslip-2026-12-'), [pdf.status, head, pdf.headers.get('content-disposition')]);
const invA = await ADMIN.call('POST', '/invitations', { email: a.email, roleCodes: ['EMPLOYEE'], employeeId: a.id });
const EA = new Session();
await EA.call('POST', '/invitations/accept', { token: tokenOf(invA.json.data.inviteUrl), fullName: 'Ava Test', password: pw });
const mySlips = await EA.call('GET', '/me/payslips');
check('employee sees only own published payslip', mySlips.status === 200 && mySlips.json.data.length === 1 && mySlips.json.data[0].id === slipA.id && mySlips.json.data[0].employeeId === a.id, mySlips.json);
const myPdf = await EA.raw(`/me/payslips/${slipA.id}/download`);
if (process.env.PAYSLIP_OUT) (await import('node:fs')).writeFileSync(process.env.PAYSLIP_OUT, myPdf.bytes);
const otherPdf = await EA.raw(`/me/payslips/${slipB.id}/download`);
check('employee downloads own payslip but not a colleague\'s', myPdf.status === 200 && otherPdf.status === 404, [myPdf.status, otherPdf.status]);
const empAdmin = await EA.raw(`/payslips/${slipB.id}/download`);
const crossPdf = await OTHER.raw(`/payslips/${slipA.id}/download`);
check('company payslip download needs permission and tenant', empAdmin.status === 403 && crossPdf.status === 404, [empAdmin.status, crossPdf.status]);
const regen = await ADMIN.call('POST', `/payslips/${slipA.id}/regenerate`, { version: slipA.version });
const afterRegen = (await ADMIN.call('GET', `/payroll-runs/${R.id}/payslips`)).json.data;
const oldPdf = await EA.raw(`/me/payslips/${slipA.id}/download`);
check('regeneration creates a new version and supersedes the old', regen.status === 200 && regen.json.data.versionNo === 2 && regen.json.data.status === 'PUBLISHED'
  && afterRegen.length === 3 && afterRegen.some(p => p.id === regen.json.data.id) && oldPdf.status === 404, [regen.json, oldPdf.status]);
const regenOld = await ADMIN.call('POST', `/payslips/${slipA.id}/regenerate`, { version: slipA.version + 1 });
check('superseded payslip cannot be regenerated', regenOld.status === 409, regenOld.json);
const hist = (await ADMIN.call('GET', `/payroll-runs/${R.id}/history`)).json.data.map(e => e.action);
check('history keeps every step', ['CREATED', 'CALCULATED', 'RECALCULATED', 'SUBMITTED', 'REJECTED', 'WITHDRAWN', 'APPROVED', 'FINALIZED'].every(x => hist.includes(x)), hist);
const depts = await ADMIN.call('GET', `/payroll-runs/${R.id}/departments`);
check('department totals', depts.status === 200 && depts.json.data.reduce((s, d) => s + d.headcount, 0) === 3, depts.json);
const crossRun = await OTHER.call('GET', `/payroll-runs/${R.id}`);
const crossRes = await OTHER.call('GET', `/payroll-runs/${R.id}/results/${a.id}`);
check('other company cannot see the run', crossRun.status === 404 && crossRes.status === 404, [crossRun.json, crossRes.json]);
const finRead = await FIN.call('GET', `/payroll-runs/${R.id}/results`);
check('finance can review results', finRead.status === 200 && finRead.json.data.length === 3, finRead.json);

const per2 = await ADMIN.call('POST', '/payroll-periods', { code: '2027-01', paymentDate: '2027-01-30' });
const del = await ADMIN.call('DELETE', `/payroll-periods/${per2.json.data.id}?version=${per2.json.data.version}`);
check('unused open period deleted', per2.status === 201 && per2.json.data.paymentDate === '2027-01-30' && del.status === 200, [per2.json, del.json]);
const delFinal = await ADMIN.call('DELETE', `/payroll-periods/${P.id}?version=${finalP.version}`);
check('finalized period cannot be deleted', delFinal.status === 409 && delFinal.json.reason === 'PERIOD_IN_USE', delFinal.json);
done();
