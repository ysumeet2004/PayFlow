import { Session, check, done } from './lib.mjs';
const stamp = Date.now();
const pw = 'Str0ng!Passphrase#' + (stamp % 1000);
const mail = (n) => `${n}.${stamp}@example.test`;
const tokenOf = (url) => url.split('/invite/')[1];

const ADMIN = new Session();
await ADMIN.call('POST', '/auth/register', { fullName: 'Paula Pay', email: mail('paula'), password: pw, companyName: 'Payments Co ' + stamp });
const OTHER = new Session();
await OTHER.call('POST', '/auth/register', { fullName: 'Oli Other', email: mail('oli'), password: pw, companyName: 'Other Payments ' + stamp });
for (const S of [ADMIN, OTHER]) {
  const me = (await S.call('GET', '/memberships')).json.data[0];
  await S.call('PUT', `/memberships/${me.id}/roles`, { roleCodes: ['COMPANY_ADMIN', 'HR', 'PAYROLL_ADMIN'], version: me.version });
  await S.call('POST', '/auth/refresh');
}
const accept = async (body, name) => {
  const inv = await ADMIN.call('POST', '/invitations', body);
  const S = new Session();
  await S.call('POST', '/invitations/accept', { token: tokenOf(inv.json.data.inviteUrl), fullName: name, password: pw });
  return S;
};
const FIN = await accept({ email: mail('fin'), fullName: 'Fin One', roleCodes: ['FINANCE'] }, 'Fin One');
const FIN2 = await accept({ email: mail('fia'), fullName: 'Fia Two', roleCodes: ['FINANCE'] }, 'Fia Two');

const draft = (await ADMIN.call('GET', '/payroll-settings')).json.data.draft;
const saved = await ADMIN.call('PUT', '/payroll-settings/draft', { effectiveFrom: draft.effectiveFrom, payDayRule: 'LAST_WORKING_DAY', cutoffDayOffset: 0,
  prorationBasis: 'CALENDAR_DAYS', standardMinutesPerDay: 480, overtimeEnabled: false, overtimeMultiplier: 1.5, overtimeBaseComponentCode: 'BASIC',
  netRounding: 'NONE', separationOfDuties: true, publishPayslipsOn: 'PAYMENT_COMPLETION', missingAttendancePolicy: 'PRESENT',
  workingDays: ['MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY'], version: draft.version });
await ADMIN.call('POST', '/payroll-settings/draft/activate', { version: saved.json.data.draft.version });

const mk = async (first) => (await ADMIN.call('POST', '/employees', { employmentType: 'FULL_TIME', hireDate: '2026-01-05', firstName: first, lastName: 'Pay', email: mail(first.toLowerCase()) })).json.data;
const a = await mk('Amy');
const b = await mk('Bob');
const c = await mk('Cid');
for (const [e, ctc] of [[a, '1200000'], [b, '900000'], [c, '600000']]) {
  await ADMIN.call('POST', `/employees/${e.id}/salary`, { annualCtc: ctc, effectiveFrom: '2026-04-01', reason: 'JOINING' });
}
await ADMIN.call('POST', `/employees/${a.id}/bank-accounts`, { accountHolderName: 'Amy Pay', accountNumber: '111122223333', bankCode: 'HDFC0001234', bankName: 'HDFC Bank' });
await ADMIN.call('POST', `/employees/${b.id}/bank-accounts`, { accountHolderName: '=Bob Pay', accountNumber: '444455556666', bankCode: 'ICIC0004321', bankName: 'ICICI Bank' });
const EA = await accept({ email: a.email, roleCodes: ['EMPLOYEE'], employeeId: a.id }, 'Amy Pay');

const period = (await ADMIN.call('POST', '/payroll-periods', { code: '2026-12' })).json.data;
let run = (await ADMIN.call('POST', `/payroll-periods/${period.id}/runs`, {})).json.data;
run = (await ADMIN.call('POST', `/payroll-runs/${run.id}/calculate`, { version: run.version })).json.data;
for (const w of (await ADMIN.call('GET', `/payroll-runs/${run.id}/exceptions`)).json.data.filter(x => x.status === 'OPEN')) {
  await ADMIN.call('POST', `/payroll-exceptions/${w.id}/acknowledge`, { note: 'Known', version: w.version });
}
run = (await ADMIN.call('GET', `/payroll-runs/${run.id}`)).json.data;
run = (await ADMIN.call('POST', `/payroll-runs/${run.id}/submit`, { version: run.version })).json.data;
run = (await FIN.call('POST', `/payroll-runs/${run.id}/approve`, { version: run.version })).json.data;
const fin = await ADMIN.call('POST', `/payroll-runs/${run.id}/finalize`, { version: run.version });
check('payroll finalized for payment', fin.status === 200 && fin.json.data.status === 'FINALIZED', fin.json);
const slips = (await ADMIN.call('GET', `/payroll-runs/${run.id}/payslips`)).json.data;
check('payslips wait for payment before publishing', slips.length === 3 && slips.every(s => s.status === 'GENERATED'), slips.map(s => s.status));
const before = await EA.call('GET', '/me/payslips');
check('employee sees no payslip before payment', before.status === 200 && before.json.data.length === 0, before.json);

const early = await FIN.call('POST', `/payroll-runs/${run.id}/payment-batches`, { idempotencyKey: 'short' });
check('idempotency key validated', early.status === 400, early.json);
const key = 'batch-' + stamp;
const batch = await FIN.call('POST', `/payroll-runs/${run.id}/payment-batches`, { idempotencyKey: key });
check('batch created from the finalized run', batch.status === 201 && batch.json.data.status === 'DRAFT' && batch.json.data.transactionCount === 3
  && Math.abs(Number(batch.json.data.totalAmount) - Number(fin.json.data.totalNet)) < 0.001, batch.json);
const B = batch.json.data;
const replay = await FIN.call('POST', `/payroll-runs/${run.id}/payment-batches`, { idempotencyKey: key });
check('same idempotency key returns the same batch', replay.json.data.id === B.id, replay.json);
const second = await FIN.call('POST', `/payroll-runs/${run.id}/payment-batches`, { idempotencyKey: 'another-' + stamp });
check('second batch for the run rejected', second.status === 409 && second.json.reason === 'BATCH_EXISTS', second.json);
let txs = (await FIN.call('GET', `/payment-batches/${B.id}/transactions`)).json.data;
const txOf = (e) => txs.filter(t => t.employeeId === e.id && t.latest)[0];
check('missing bank details fail up front', txOf(c).status === 'FAILED' && txOf(c).failureReason === 'MISSING_BANK_DETAILS' && txOf(a).status === 'PENDING'
  && txOf(a).bankLast4 === '3333', txs.map(t => [t.employeeCode, t.status, t.failureReason]));
const adminCreate = await ADMIN.call('POST', `/payroll-runs/${run.id}/payment-batches`, { idempotencyKey: 'admin-' + stamp });
check('payroll admin cannot create payments', adminCreate.status === 403, adminCreate.json);

const preAuthPay = await FIN.call('POST', `/payments/${txOf(a).id}/outcome`, { status: 'PAID', reference: 'UTR1', version: txOf(a).version });
check('outcomes need an authorized batch', preAuthPay.status === 400, preAuthPay.json);
const selfAuth = await FIN.call('POST', `/payment-batches/${B.id}/authorize`, { version: B.version });
check('creator cannot authorize', selfAuth.status === 403 && selfAuth.json.reason === 'SEPARATION_OF_DUTIES', selfAuth.json);
const auth = await FIN2.call('POST', `/payment-batches/${B.id}/authorize`, { comment: 'Checked totals', version: B.version });
check('second finance user authorizes', auth.status === 200 && auth.json.data.status === 'AUTHORIZED' && auth.json.data.hasBankFile, auth.json);
const file = await FIN.raw(`/payment-batches/${B.id}/bank-file`);
const csv = new TextDecoder().decode(file.bytes);
check('bank file lists pending transfers with full account numbers', file.status === 200 && csv.includes('111122223333') && csv.includes('444455556666')
  && !csv.includes(c.employeeCode) && file.headers.get('content-disposition').startsWith('attachment'), csv);
check('bank file neutralises spreadsheet formulas', csv.includes("'=Bob Pay") && !csv.includes(',=Bob'), csv);
check('account numbers exported verbatim', csv.split('\n').slice(1).filter(Boolean).every(l => /,(111122223333|444455556666),/.test(l)) && !csv.includes("'1111"), csv);
const empFile = await EA.raw(`/payment-batches/${B.id}/bank-file`);
const adminFile = await ADMIN.raw(`/payment-batches/${B.id}/bank-file`);
check('bank file restricted to payment managers', empFile.status === 403 && adminFile.status === 403, [empFile.status, adminFile.status]);
const cancelAuth = await FIN.call('POST', `/payment-batches/${B.id}/cancel`, { reason: 'x', version: auth.json.data.version });
check('authorized batch cannot be cancelled', cancelAuth.status === 409, cancelAuth.json);

const noRef = await FIN.call('POST', `/payments/${txOf(a).id}/outcome`, { status: 'PAID', version: txOf(a).version });
check('bank transfer needs a reference', noRef.status === 400, noRef.json);
const paid = await FIN.call('POST', `/payments/${txOf(a).id}/outcome`, { status: 'PAID', reference: 'UTR0001', paidOn: '2026-12-14', version: txOf(a).version });
check('payment marked paid', paid.status === 200 && paid.json.data.status === 'PAID' && paid.json.data.paidAt, paid.json);
const after = await EA.call('GET', '/me/payslips');
check('payslip published when paid', after.json.data.length === 1 && after.json.data[0].status === 'PUBLISHED', after.json);
const note = (await EA.call('GET', '/me/notifications')).json.data.items.find(n => n.type === 'PAYSLIP_PUBLISHED');
check('employee notified when the payslip is published', note && note.message.includes('December 2026'), note);
const again = await FIN.call('POST', `/payments/${txOf(a).id}/outcome`, { status: 'FAILED', failureReason: 'x', version: paid.json.data.version });
check('settled payment cannot change', again.status === 400, again.json);
const noReason = await FIN.call('POST', `/payments/${txOf(b).id}/outcome`, { status: 'FAILED', version: txOf(b).version });
check('failure needs a reason', noReason.status === 400, noReason.json);
const failed = await FIN.call('POST', `/payments/${txOf(b).id}/outcome`, { status: 'FAILED', failureReason: 'Account closed', version: txOf(b).version });
let bv = (await FIN.call('GET', `/payment-batches/${B.id}`)).json.data;
check('batch partially failed when nothing is pending', failed.status === 200 && bv.status === 'PARTIALLY_FAILED' && bv.completedAt && bv.paidCount === 1 && bv.failedCount === 2, bv);

txs = (await FIN.call('GET', `/payment-batches/${B.id}/transactions`)).json.data;
const noBank = await FIN.call('POST', `/payments/${txOf(c).id}/retry`, { version: txOf(c).version });
check('retry by transfer still needs a verified account', noBank.status === 422 && noBank.json.reason === 'NO_VERIFIED_BANK_ACCOUNT', noBank.json);
const cash = await FIN.call('POST', `/payments/${txOf(c).id}/retry`, { method: 'CASH', version: txOf(c).version });
check('retry as cash creates attempt 2', cash.status === 200 && cash.json.data.attemptNo === 2 && cash.json.data.status === 'PENDING' && cash.json.data.method === 'CASH', cash.json);
const retryB = await FIN.call('POST', `/payments/${txOf(b).id}/retry`, { version: failed.json.data.version });
check('failed transfer retried', retryB.status === 200 && retryB.json.data.attemptNo === 2 && retryB.json.data.previousAttemptId === txOf(b).id, retryB.json);
const oldRetry = await FIN.call('POST', `/payments/${txOf(b).id}/retry`, { version: failed.json.data.version });
check('only the latest failed attempt can be retried', oldRetry.status === 409, oldRetry.json);
bv = (await FIN.call('GET', `/payment-batches/${B.id}`)).json.data;
check('batch processing again after retries', bv.status === 'PROCESSING' && !bv.completedAt, bv);

const badCsv = `transaction_id,status,reference,paid_date,failure_reason\n${retryB.json.data.id},PAID,UTR0002,2026-12-14,\n00000000-0000-0000-0000-000000000000,PAID,UTR9,,\n`;
const bad = await FIN.upload(`/payment-batches/${B.id}/reconcile`, 'recon.csv', badCsv);
const stillPending = (await FIN.call('GET', `/payment-batches/${B.id}/transactions`)).json.data.find(t => t.id === retryB.json.data.id);
check('reconciliation is all-or-nothing', bad.status === 400 && bad.json.errors.some(e => e.field.startsWith('row 3')) && stillPending.status === 'PENDING', [bad.json, stillPending.status]);
const goodCsv = `transaction_id,status,reference,paid_date,failure_reason\n${retryB.json.data.id},PAID,UTR0002,2026-12-14,\n${cash.json.data.id},paid,,2026-12-14,\n`;
const good = await FIN.upload(`/payment-batches/${B.id}/reconcile`, 'recon.csv', goodCsv);
bv = (await FIN.call('GET', `/payment-batches/${B.id}`)).json.data;
check('reconciliation settles the batch', good.status === 200 && good.json.data.applied === 2 && bv.status === 'COMPLETED' && bv.paidCount === 3
  && Math.abs(Number(bv.paidAmount) - Number(bv.totalAmount)) < 0.001, [good.json, bv]);
const lateFile = await FIN.raw(`/payment-batches/${B.id}/bank-file`);
check('no bank file once nothing is pending', lateFile.status === 409 && !bv.hasBankFile, [lateFile.status, bv.hasBankFile]);
const allSlips = (await ADMIN.call('GET', `/payroll-runs/${run.id}/payslips`)).json.data;
check('every paid employee has a published payslip', allSlips.every(s => s.status === 'PUBLISHED'), allSlips.map(s => s.status));

const cross = await OTHER.call('GET', `/payment-batches/${B.id}`);
const crossTx = await OTHER.call('POST', `/payments/${txOf(a).id}/outcome`, { status: 'PAID', reference: 'x', version: 0 });
check('other company cannot see or change payments', cross.status === 404 && crossTx.status === 403, [cross.json, crossTx.json]);
const empList = await EA.call('GET', '/payment-batches');
check('employees cannot list payments', empList.status === 403, empList.json);
const runAfter = (await ADMIN.call('GET', `/payroll-runs/${run.id}`)).json.data;
check('payments never change payroll', runAfter.status === 'FINALIZED' && runAfter.totalNet === fin.json.data.totalNet, runAfter);
done();
