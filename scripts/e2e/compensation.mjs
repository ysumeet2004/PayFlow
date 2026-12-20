import { Session, check, done } from './lib.mjs';
const stamp = Date.now();
const pw = 'Str0ng!Passphrase#' + (stamp % 1000);
const mail = (n) => `${n}.${stamp}@example.test`;
const tokenOf = (url) => url.split('/invite/')[1];

const ADMIN = new Session();
await ADMIN.call('POST', '/auth/register', { fullName: 'Pat Payroll', email: mail('pat'), password: pw, companyName: 'Comp Co ' + stamp });
const OTHER = new Session();
await OTHER.call('POST', '/auth/register', { fullName: 'Oli Other', email: mail('oli'), password: pw, companyName: 'Other Comp ' + stamp });
for (const S of [ADMIN, OTHER]) {
  const me = (await S.call('GET', '/memberships')).json.data[0];
  const g = await S.call('PUT', `/memberships/${me.id}/roles`, { roleCodes: ['COMPANY_ADMIN', 'HR', 'PAYROLL_ADMIN'], version: me.version });
  check('admin takes HR and payroll roles', g.status === 200, g.json);
  await S.call('POST', '/auth/refresh');
}

const comps = await ADMIN.call('GET', '/salary-components');
check('seeded components listed', comps.status === 200 && comps.json.data.some(c => c.code === 'BASIC'), comps.json);
const structs = await ADMIN.call('GET', '/salary-structures');
const std = structs.json.data.find(s => s.isDefault);
const stdActive = std?.versions.find(v => v.status === 'ACTIVE');
check('default structure has active version', structs.status === 200 && stdActive && stdActive.items.length > 0, structs.json);

const pv = await ADMIN.call('POST', `/salary-structure-versions/${stdActive.id}/preview`, { annualCtc: '1200000' });
check('preview monthly CTC as string', pv.status === 200 && pv.json.data.monthlyCtc === '100000.00', pv.json);
const sum = (a) => a.reduce((x, y) => x + Number(y), 0);
check('preview earnings + employer = CTC', pv.status === 200 && Math.abs(Number(pv.json.data.grossEarnings) + Number(pv.json.data.employerContributions) - 100000) < 0.001, pv.json?.data);

const emp = await ADMIN.call('POST', '/employees', { employmentType: 'FULL_TIME', hireDate: '2025-04-01', firstName: 'Sal', lastName: 'Ary', email: mail('sal') });
const eid = emp.json.data.id;
const early = await ADMIN.call('POST', `/employees/${eid}/salary`, { annualCtc: '900000', effectiveFrom: '2025-03-01', reason: 'JOINING' });
check('assignment before hire rejected', early.status === 400, early.json);
const badReason = await ADMIN.call('POST', `/employees/${eid}/salary`, { annualCtc: '900000', effectiveFrom: '2026-04-01', reason: 'REVISION' });
check('first assignment must be JOINING', badReason.status === 400, badReason.json);
const low = await ADMIN.call('POST', `/employees/${eid}/salary`, { annualCtc: '1000', effectiveFrom: '2026-04-01', reason: 'JOINING' });
check('CTC too low rejected', low.status === 422 && low.json.reason === 'CTC_TOO_LOW', low.json);
const join = await ADMIN.call('POST', `/employees/${eid}/salary`, { annualCtc: '900000', effectiveFrom: '2026-04-01', reason: 'JOINING' });
check('joining assignment uses default structure', join.status === 201 && join.json.data.structureVersionId === stdActive.id && join.json.data.breakdown.monthlyCtc === '75000.00', join.json);
const same = await ADMIN.call('POST', `/employees/${eid}/salary`, { annualCtc: '950000', effectiveFrom: '2026-04-01', reason: 'REVISION' });
check('revision on same start date rejected', same.status === 422 && same.json.reason === 'ASSIGNMENT_OVERLAP', same.json);
const rev = await ADMIN.call('POST', `/employees/${eid}/salary`, { annualCtc: '1080000', effectiveFrom: '2026-06-01', reason: 'REVISION', notes: 'Annual raise' });
check('revision created', rev.status === 201 && rev.json.data.annualCtc === '1080000.00', rev.json);
const hist = await ADMIN.call('GET', `/employees/${eid}/salary`);
check('previous assignment closed the day before', hist.status === 200 && hist.json.data.length === 2 && hist.json.data[1].effectiveTo === '2026-05-31' && hist.json.data[0].effectiveTo == null, hist.json?.data?.map(a => [a.effectiveFrom, a.effectiveTo]));
const again = await ADMIN.call('POST', `/employees/${eid}/salary`, { annualCtc: '1100000', effectiveFrom: '2026-05-01', reason: 'JOINING' });
check('JOINING only once', again.status === 400, again.json);
const basicCode = stdActive.items.find(i => i.calculationType !== 'BALANCING')?.componentCode;
const ovr = await ADMIN.call('POST', `/employees/${eid}/salary`, { annualCtc: '1200000', effectiveFrom: '2026-07-01', reason: 'PROMOTION', overrides: { NOPE: '10' } });
check('override of unknown component rejected', ovr.status === 400, ovr.json);
const promo = await ADMIN.call('POST', `/employees/${eid}/salary`, { annualCtc: '1200000', effectiveFrom: '2026-07-01', reason: 'PROMOTION' });
const removed = await ADMIN.call('DELETE', `/employees/${eid}/salary/${promo.json.data.id}?version=${promo.json.data.version}`);
const afterRemove = await ADMIN.call('GET', `/employees/${eid}/salary`);
check('removing latest reopens previous', promo.status === 201 && removed.status === 200 && afterRemove.json.data.length === 2 && afterRemove.json.data[0].effectiveTo == null, afterRemove.json?.data?.map(a => [a.effectiveFrom, a.effectiveTo]));
const removeOld = await ADMIN.call('DELETE', `/employees/${eid}/salary/${hist.json.data[1].id}?version=${hist.json.data[1].version}`);
check('cannot remove non-latest', removeOld.status === 422 && removeOld.json.reason === 'ASSIGNMENT_NOT_LATEST', removeOld.json);

const lta = await ADMIN.call('POST', '/salary-components', { code: 'lta', name: 'Leave Travel', kind: 'EARNING', calculationType: 'PERCENT_OF_COMPONENT' });
const bonus = await ADMIN.call('POST', '/salary-components', { code: 'FLEX', name: 'Flexi Pay', kind: 'EARNING', calculationType: 'BALANCING' });
const basic = comps.json.data.find(c => c.code === 'BASIC');
check('components created, code upper-cased', lta.status === 201 && lta.json.data.code === 'LTA' && bonus.status === 201, [lta.json, bonus.json]);
const badBal = await ADMIN.call('POST', '/salary-components', { code: 'BADBAL', name: 'Bad Bal', kind: 'DEDUCTION', calculationType: 'BALANCING' });
check('balancing deduction rejected', badBal.status === 400, badBal.json);
const ns = await ADMIN.call('POST', '/salary-structures', { code: 'interns', name: 'Interns', effectiveFrom: '2026-01-01' });
const draft = ns.json.data.versions[0];
check('new structure starts with a draft', ns.status === 201 && draft.status === 'DRAFT' && !ns.json.data.isDefault, ns.json);
const cyc = await ADMIN.call('PUT', `/salary-structure-versions/${draft.id}/items`, { version: draft.version, items: [
  { componentId: lta.json.data.id, calculationType: 'PERCENT_OF_COMPONENT', value: '10', baseComponentId: lta.json.data.id }] });
check('self-referencing percentage rejected', cyc.status === 422, cyc.json);
const items = await ADMIN.call('PUT', `/salary-structure-versions/${draft.id}/items`, { version: draft.version, items: [
  { componentId: basic.id, calculationType: 'PERCENT_OF_CTC', value: '50' },
  { componentId: lta.json.data.id, calculationType: 'PERCENT_OF_COMPONENT', value: '10', baseComponentId: basic.id },
  { componentId: bonus.json.data.id, calculationType: 'BALANCING' }] });
const saved = items.json?.data?.versions?.[0];
check('draft items saved', items.status === 200 && saved.items.length === 3, items.json);
const stale = await ADMIN.call('POST', `/salary-structure-versions/${draft.id}/activate`, { version: draft.version });
check('stale draft version rejected', stale.status === 409, stale.json);
const act = await ADMIN.call('POST', `/salary-structure-versions/${draft.id}/activate`, { version: saved.version });
const activeV = act.json?.data?.versions?.[0];
check('draft activated', act.status === 200 && activeV.status === 'ACTIVE', act.json);
const edit = await ADMIN.call('PUT', `/salary-structure-versions/${draft.id}/items`, { version: activeV.version, items: [{ componentId: basic.id, calculationType: 'PERCENT_OF_CTC', value: '60' }] });
check('active version is immutable', edit.status === 409, edit.json);
const kind = await ADMIN.call('PUT', `/salary-components/${lta.json.data.id}`, { code: 'LTA', name: 'Leave Travel', kind: 'DEDUCTION', calculationType: 'PERCENT_OF_COMPONENT', version: lta.json.data.version });
check('component type locked while in active structure', kind.status === 409 && kind.json.reason === 'COMPONENT_IN_USE', kind.json);
const rename = await ADMIN.call('PUT', `/salary-components/${lta.json.data.id}`, { code: 'LTA', name: 'Leave Travel Allowance', kind: 'EARNING', calculationType: 'PERCENT_OF_COMPONENT', version: lta.json.data.version });
check('component rename allowed', rename.status === 200 && rename.json.data.name === 'Leave Travel Allowance', rename.json);
const arch = await ADMIN.call('POST', `/salary-components/${lta.json.data.id}/archive`, { version: rename.json.data.version });
check('cannot archive component in use', arch.status === 409, arch.json);
const d2 = await ADMIN.call('POST', `/salary-structures/${ns.json.data.id}/versions`, { effectiveFrom: '2025-12-01' });
const d2v = d2.json?.data?.versions?.find(v => v.status === 'DRAFT');
check('new draft copies items', d2.status === 201 && d2v.items.length === 3 && d2v.versionNo === 2, d2.json);
const d2act = await ADMIN.call('POST', `/salary-structure-versions/${d2v.id}/activate`, { version: d2v.version });
check('draft must start after active version', d2act.status === 422 && d2act.json.reason === 'STRUCTURE_EFFECTIVE_DATE', d2act.json);
const disc = await ADMIN.call('DELETE', `/salary-structure-versions/${d2v.id}?version=${d2v.version}`);
check('draft discarded', disc.status === 200 && disc.json.data.versions.length === 1, disc.json);
const mkStale = await ADMIN.call('POST', `/salary-structures/${ns.json.data.id}/make-default`, { version: 99 });
check('make-default needs current version', mkStale.status === 409, mkStale.json);
const mk = await ADMIN.call('POST', `/salary-structures/${ns.json.data.id}/make-default`, { version: ns.json.data.version });
const all = await ADMIN.call('GET', '/salary-structures');
check('single default structure', mk.status === 200 && all.json.data.filter(s => s.isDefault).length === 1 && all.json.data.find(s => s.isDefault).id === ns.json.data.id, all.json);

const e2 = await ADMIN.call('POST', '/employees', { employmentType: 'INTERN', hireDate: '2025-06-01', firstName: 'Ina', lastName: 'Intern', email: mail('ina') });
const notYet = await ADMIN.call('POST', `/employees/${e2.json.data.id}/salary`, { structureVersionId: activeV.id, annualCtc: '300000', effectiveFrom: '2025-06-01', reason: 'JOINING' });
check('structure version must be in effect on start date', notYet.status === 400, notYet.json);
const okIntern = await ADMIN.call('POST', `/employees/${e2.json.data.id}/salary`, { structureVersionId: activeV.id, annualCtc: '300000', effectiveFrom: '2026-02-01', reason: 'JOINING' });
check('intern structure assignment', okIntern.status === 201 && okIntern.json.data.structureName === 'Interns', okIntern.json);
const v1Std = await ADMIN.call('POST', `/employees/${e2.json.data.id}/salary`, { structureVersionId: stdActive.id, annualCtc: '360000', effectiveFrom: '2026-08-01', reason: 'REVISION' });
check('revision onto another structure', v1Std.status === 201 && v1Std.json.data.structureName === 'Standard Structure', v1Std.json);

const own = await ADMIN.call('POST', '/employees', { employmentType: 'FULL_TIME', hireDate: '2025-04-01', firstName: 'Pat', lastName: 'Payroll', email: mail('pat') });
const meM = (await ADMIN.call('GET', '/memberships')).json.data.find(x => x.email === mail('pat'));
await ADMIN.call('PUT', `/memberships/${meM.id}/employee`, { employeeId: own.json.data.id, version: meM.version });
await ADMIN.call('POST', '/auth/refresh');
const selfPay = await ADMIN.call('POST', `/employees/${own.json.data.id}/salary`, { annualCtc: '9000000', effectiveFrom: '2025-04-01', reason: 'JOINING' });
check('payroll admin cannot set own salary', selfPay.status === 403 && selfPay.json.reason === 'SELF_ACTION_FORBIDDEN', selfPay.json);

const xs = await OTHER.call('GET', `/employees/${eid}/salary`);
check('other tenant cannot read salary', xs.status === 404, xs.json);
const xa = await OTHER.call('POST', `/employees/${eid}/salary`, { annualCtc: '900000', effectiveFrom: '2026-09-01', reason: 'REVISION' });
check('other tenant cannot assign salary', xa.status === 404, xa.json);
const xp = await OTHER.call('POST', `/salary-structure-versions/${stdActive.id}/preview`, { annualCtc: '1200000' });
check('other tenant cannot use structure', xp.status === 404, xp.json);

const inv = await ADMIN.call('POST', '/invitations', { email: mail('sal'), roleCodes: ['EMPLOYEE'], employeeId: eid });
const E = new Session();
await E.call('POST', '/invitations/accept', { token: tokenOf(inv.json.data.inviteUrl), fullName: 'Sal Ary', password: pw });
const eHist = await E.call('GET', `/employees/${eid}/salary`);
check('employee cannot use admin salary endpoint', eHist.status === 403, eHist.json);
const mine = await E.call('GET', '/me/salary');
check('no self salary endpoint (salary visible via payslips only)', mine.status === 404 || mine.status === 403, mine.status);
done();
