import { Session, check, done } from './lib.mjs';
const stamp = Date.now();
const pw = 'Str0ng!Passphrase#' + (stamp % 1000);
const mail = (n) => `${n}.${stamp}@example.test`;
const tokenOf = (url) => url.split('/invite/')[1];

const ADMIN = new Session();
await ADMIN.call('POST', '/auth/register', { fullName: 'Sam Setup', email: mail('sam'), password: pw, companyName: 'Onboard Co ' + stamp });
const OTHER = new Session();
await OTHER.call('POST', '/auth/register', { fullName: 'Oz Other', email: mail('oz'), password: pw, companyName: 'Other Onboard ' + stamp });
for (const S of [ADMIN, OTHER]) {
  const me = (await S.call('GET', '/memberships')).json.data[0];
  await S.call('PUT', `/memberships/${me.id}/roles`, { roleCodes: ['COMPANY_ADMIN', 'HR', 'PAYROLL_ADMIN'], version: me.version });
  await S.call('POST', '/auth/refresh');
}
const dept = await ADMIN.call('POST', '/departments', { name: 'Operations', code: 'OPS' });

const badInv = await ADMIN.call('POST', '/invitations', { email: mail('x'), roleCodes: ['EMPLOYEE', 'MANAGER'], purpose: 'SELF_ONBOARDING' });
check('self-onboarding invite grants only EMPLOYEE', badInv.status === 400, badInv.json);
const inv = await ADMIN.call('POST', '/invitations', { email: mail('nia'), fullName: 'Nia New', roleCodes: ['EMPLOYEE'], purpose: 'SELF_ONBOARDING' });
check('self-onboarding invitation issued', inv.status === 201 && inv.json.data.invitation.purpose === 'SELF_ONBOARDING', inv.json);
const N = new Session();
const acc = await N.call('POST', '/invitations/accept', { token: tokenOf(inv.json.data.inviteUrl), fullName: 'Nia New', password: pw });
check('invitee accepts', acc.status === 200 && acc.json.data.me.activeCompany.employeeId == null, acc.json?.data?.me?.activeCompany);

const v0 = await N.call('GET', '/me/onboarding');
check('state NOT_STARTED', v0.status === 200 && v0.json.data.state === 'NOT_STARTED', v0.json);
const prof0 = await N.call('GET', '/me/profile');
check('no profile before submitting', prof0.status === 404, prof0.json);
const bad = await N.call('PUT', '/me/onboarding', { lastName: 'New' });
check('submission validated', bad.status === 400, bad.json);
const details = { firstName: 'Nia', lastName: 'New', phone: '+91 90000 11111', dateOfBirth: '1996-03-14', city: 'Chennai', countryCode: 'IN',
  emergencyContactName: 'Ravi New', emergencyContactPhone: '+91 90000 22222', taxId: 'NIANE1234X',
  bankAccount: { accountHolderName: 'Nia New', accountNumber: '998877665544', bankCode: 'HDFC0001234', bankName: 'HDFC' } };
const sub = await N.call('PUT', '/me/onboarding', details);
const p = sub.json?.data?.profile;
check('submission creates pending employee', sub.status === 200 && sub.json.data.state === 'SUBMITTED' && p.employmentStatus === 'PENDING_REVIEW'
  && p.onboardingSource === 'SELF_ONBOARDING' && p.email === mail('nia') && p.hireDate == null && p.taxIdMasked === 'XXXXXX234X', sub.json);
check('bank details pending and masked', sub.json?.data?.bankAccounts?.[0]?.status === 'PENDING_VERIFICATION' && !JSON.stringify(sub.json.data.bankAccounts).includes('998877665544'), sub.json?.data?.bankAccounts);
const v1 = await N.call('GET', '/me/onboarding');
check('state SUBMITTED on next request', v1.status === 200 && v1.json.data.state === 'SUBMITTED' && v1.json.data.profile.id === p.id, v1.json);

const pending = await ADMIN.call('GET', '/employees?status=PENDING_REVIEW');
check('HR sees pending review queue', pending.status === 200 && pending.json.data.some(e => e.id === p.id), pending.json);
const xApprove = await OTHER.call('POST', `/employees/${p.id}/onboarding/approve`, { hireDate: '2026-06-01', employmentType: 'FULL_TIME', version: 0 });
check('other tenant cannot approve', xApprove.status === 404, xApprove.json);
const emp1 = (await ADMIN.call('GET', `/employees/${p.id}`)).json.data;
const ret = await ADMIN.call('POST', `/employees/${p.id}/onboarding/return`, { reason: 'Please add your address', version: emp1.version });
check('HR returns submission with reason', ret.status === 200, ret.json);
const v2 = await N.call('GET', '/me/onboarding');
check('state CHANGES_REQUESTED with note', v2.json.data.state === 'CHANGES_REQUESTED' && v2.json.data.reviewNote === 'Please add your address', v2.json);
const noVer = await N.call('PUT', '/me/onboarding', { ...details, bankAccount: undefined, addressLine1: '12 Lake Road' });
check('resubmission needs version', noVer.status === 400, noVer.json);
const re = await N.call('PUT', '/me/onboarding', { ...details, bankAccount: { ...details.bankAccount, bankCode: 'HDFC0009999' }, addressLine1: '12 Lake Road', version: v2.json.data.profile.version });
check('resubmission clears note', re.status === 200 && re.json.data.state === 'SUBMITTED' && re.json.data.profile.addressLine1 === '12 Lake Road', re.json);
check('resubmitted bank details replace the pending ones', re.json?.data?.bankAccounts?.filter(b => b.status === 'PENDING_VERIFICATION').length === 1 && re.json.data.bankAccounts.some(b => b.status === 'PENDING_VERIFICATION' && b.bankCode === 'HDFC0009999'), re.json?.data?.bankAccounts);

const emp2 = (await ADMIN.call('GET', `/employees/${p.id}`)).json.data;
const stale = await ADMIN.call('POST', `/employees/${p.id}/onboarding/approve`, { hireDate: '2026-06-01', employmentType: 'FULL_TIME', version: emp2.version - 1 });
check('approve needs current version', stale.status === 409, stale.json);
const ok = await ADMIN.call('POST', `/employees/${p.id}/onboarding/approve`, { hireDate: '2026-06-01', employmentType: 'CONTRACT', departmentId: dept.json.data.id, version: emp2.version });
check('HR approves with job details', ok.status === 200 && ok.json.data.employmentStatus === 'ACTIVE' && ok.json.data.hireDate === '2026-06-01'
  && ok.json.data.employmentType === 'CONTRACT' && ok.json.data.department?.name === 'Operations', ok.json);
const hist = await ADMIN.call('GET', `/employees/${p.id}/status-history`);
check('status history records approval', hist.json.data.some(h => h.fromStatus === 'PENDING_REVIEW' && h.toStatus === 'ACTIVE'), hist.json);
const twice = await ADMIN.call('POST', `/employees/${p.id}/onboarding/approve`, { hireDate: '2026-06-01', employmentType: 'FULL_TIME', version: ok.json.data.version });
check('cannot approve twice', twice.status === 409, twice.json);
const v3 = await N.call('GET', '/me/onboarding');
const late = await N.call('PUT', '/me/onboarding', { ...details, bankAccount: undefined, version: ok.json.data.version });
check('completed onboarding is closed', v3.json.data.state === 'COMPLETED' && late.status === 409 && late.json.reason === 'ONBOARDING_COMPLETED', [v3.json?.data?.state, late.json]);
const prof = await N.call('GET', '/me/profile');
check('approved employee reads own profile', prof.status === 200 && prof.json.data.id === p.id, prof.json);

const memberInv = await ADMIN.call('POST', '/invitations', { email: mail('hal'), fullName: 'Hal HR', roleCodes: ['HR'] });
const H = new Session();
await H.call('POST', '/invitations/accept', { token: tokenOf(memberInv.json.data.inviteUrl), fullName: 'Hal HR', password: pw });
const hView = await H.call('GET', '/me/onboarding');
check('non-invited member has no onboarding', hView.status === 403 || hView.status === 404, hView.json);
done();
