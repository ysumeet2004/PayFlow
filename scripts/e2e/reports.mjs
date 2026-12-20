import { Session, check, done } from './lib.mjs';
const stamp = Date.now();
const pw = 'Str0ng!Passphrase#' + (stamp % 1000);
const mail = (n) => `${n}.${stamp}@example.test`;
const tokenOf = (url) => url.split('/invite/')[1];
const text = (r) => new TextDecoder().decode(r.bytes);

const ADMIN = new Session();
await ADMIN.call('POST', '/auth/register', { fullName: 'Rae Report', email: mail('rae'), password: pw, companyName: 'Reports Co ' + stamp });
const OTHER = new Session();
await OTHER.call('POST', '/auth/register', { fullName: 'Oli Other', email: mail('oli'), password: pw, companyName: 'Other Reports ' + stamp });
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
const eng = (await ADMIN.call('POST', '/departments', { name: 'Engineering', code: 'ENG' })).json.data;
const mk = async (first, extra = {}) => (await ADMIN.call('POST', '/employees', { employmentType: 'FULL_TIME', hireDate: '2026-01-05', firstName: first, lastName: 'Rep', email: mail(first.toLowerCase()), departmentId: eng.id, ...extra })).json.data;
const m = await mk('Max');
const a = await mk('Ann', { reportingManagerId: m.id });
const b = await mk('=Ben', { hireDate: '2026-12-01' });
const g = await mk('Gus', { reportingManagerId: a.id });
for (const [e, ctc] of [[m, '1500000'], [a, '1200000'], [b, '900000'], [g, '600000']]) {
  await ADMIN.call('POST', `/employees/${e.id}/salary`, { annualCtc: ctc, effectiveFrom: e.hireDate > '2026-04-01' ? e.hireDate : '2026-04-01', reason: 'JOINING' });
}
const M = await accept({ email: m.email, roleCodes: ['EMPLOYEE', 'MANAGER'], employeeId: m.id }, 'Max Rep');
const A = await accept({ email: a.email, roleCodes: ['EMPLOYEE'], employeeId: a.id }, 'Ann Rep');

const draft = (await ADMIN.call('GET', '/payroll-settings')).json.data.draft;
const saved = await ADMIN.call('PUT', '/payroll-settings/draft', { effectiveFrom: draft.effectiveFrom, payDayRule: 'LAST_WORKING_DAY', cutoffDayOffset: 0,
  prorationBasis: 'CALENDAR_DAYS', standardMinutesPerDay: 480, overtimeEnabled: false, overtimeMultiplier: 1.5, overtimeBaseComponentCode: 'BASIC',
  netRounding: 'NONE', separationOfDuties: true, publishPayslipsOn: 'FINALIZATION', missingAttendancePolicy: 'PRESENT',
  workingDays: ['MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY'], version: draft.version });
await ADMIN.call('POST', '/payroll-settings/draft/activate', { version: saved.json.data.draft.version });
const period = (await ADMIN.call('POST', '/payroll-periods', { code: '2026-12' })).json.data;
let run = (await ADMIN.call('POST', `/payroll-periods/${period.id}/runs`, {})).json.data;
run = (await ADMIN.call('POST', `/payroll-runs/${run.id}/calculate`, { version: run.version })).json.data;
check('payroll calculated for reporting', run.status === 'CALCULATED', run);

const catA = (await ADMIN.call('GET', '/reports/catalogue')).json.data.map(d => d.code);
const catF = (await FIN.call('GET', '/reports/catalogue')).json.data.map(d => d.code);
const catM = (await M.call('GET', '/reports/catalogue')).json.data.map(d => d.code);
check('catalogue follows permissions', catA.includes('EMPLOYEE_MASTER') && catA.includes('PAYROLL_REGISTER') && !catA.includes('PAYROLL_LIABILITY')
  && catF.includes('PAYROLL_LIABILITY') && !catF.includes('EMPLOYEE_MASTER') && catM.includes('TEAM_HEADCOUNT') && !catM.includes('PAYROLL_REGISTER'), [catA, catF, catM]);
const empCat = await A.call('GET', '/reports/catalogue');
check('employees have no reports', empCat.status === 403, empCat.json);

const master = await ADMIN.call('POST', '/reports/EMPLOYEE_MASTER', { format: 'CSV' });
check('employee master generated', master.status === 201 && master.json.data.status === 'COMPLETED' && master.json.data.rowCount === 4, master.json);
const mf = await ADMIN.raw(`/reports/${master.json.data.id}/download`);
const mcsv = text(mf);
check('CSV download has headers and rows', mf.status === 200 && mcsv.startsWith('Code,Name,Email') && mcsv.includes('Ann Rep')
  && mf.headers.get('content-disposition').includes('employee-master'), mcsv.slice(0, 300));
check('CSV cells are formula-safe', mcsv.includes("'=Ben Rep") && !mcsv.includes(',=Ben'), mcsv);
check('employee master has no salary data', !/ctc|salary|gross/i.test(mcsv.split('\n')[0]), mcsv.split('\n')[0]);

const reg = await ADMIN.call('POST', '/reports/PAYROLL_REGISTER', { format: 'XLSX', parameters: { runId: run.id } });
const rf = await ADMIN.raw(`/reports/${reg.json.data.id}/download`);
check('payroll register as XLSX', reg.status === 201 && reg.json.data.rowCount === run.employeeCount && rf.status === 200 && rf.bytes[0] === 0x50 && rf.bytes[1] === 0x4b
  && rf.headers.get('content-type').includes('spreadsheetml'), [reg.json, rf.status]);
const regCsv = await ADMIN.call('POST', '/reports/PAYROLL_REGISTER', { format: 'CSV', parameters: { runId: run.id } });
const rc = text(await ADMIN.raw(`/reports/${regCsv.json.data.id}/download`));
const totalLine = rc.trim().split('\n').pop();
check('register total matches the run', totalLine.startsWith('Total') && Math.abs(Number(totalLine.split(',').pop()) - Number(run.totalNet)) < 0.01, [totalLine, run.totalNet]);
const pdf = await ADMIN.call('POST', '/reports/DEPARTMENT_COST', { format: 'PDF', parameters: { runId: run.id } });
const pf = await ADMIN.raw(`/reports/${pdf.json.data.id}/download`);
check('department cost as PDF', pf.status === 200 && text(pf).startsWith('%PDF') && pf.headers.get('content-type') === 'application/pdf', pf.status);
for (const t of ['COMPONENT_SUMMARY', 'PAYROLL_VARIANCE', 'PAYROLL_EXCEPTIONS']) {
  const r = await ADMIN.call('POST', `/reports/${t}`, { format: 'CSV', parameters: { runId: run.id } });
  check(`${t.toLowerCase()} generated`, r.status === 201 && r.json.data.rowCount >= 1, r.json);
}
for (const [t, params] of [['HEADCOUNT', {}], ['JOINERS_LEAVERS', { from: '2026-12-01', to: '2026-12-31' }], ['LEAVE_BALANCES', { year: '2026' }],
  ['LEAVE_TAKEN', { from: '2026-01-01', to: '2026-12-31' }], ['ATTENDANCE_SUMMARY', { from: '2026-12-01', to: '2026-12-31' }]]) {
  const r = await ADMIN.call('POST', `/reports/${t}`, { format: 'PDF', parameters: params });
  check(`${t.toLowerCase()} generated`, r.status === 201, r.json);
}
const joiners = await ADMIN.call('POST', '/reports/JOINERS_LEAVERS', { format: 'CSV', parameters: { from: '2026-12-01', to: '2026-12-31' } });
check('joiners in range only', joiners.json.data.rowCount === 1, joiners.json);

const missing = await ADMIN.call('POST', '/reports/PAYROLL_REGISTER', { format: 'CSV' });
check('required parameters validated', missing.status === 400, missing.json);
const badRange = await ADMIN.call('POST', '/reports/LEAVE_TAKEN', { format: 'CSV', parameters: { from: '2026-12-31', to: '2026-01-01' } });
check('date range validated', badRange.status === 400, badRange.json);
const badFormat = await ADMIN.call('POST', '/reports/HEADCOUNT', { format: 'DOCX' });
check('format validated', badFormat.status === 400, badFormat.json);
const unknown = await ADMIN.call('POST', '/reports/NOPE', { format: 'CSV' });
check('unknown report is 404', unknown.status === 404, unknown.json);
const liab = await ADMIN.call('POST', '/reports/PAYROLL_LIABILITY', { format: 'CSV', parameters: { runId: run.id } });
check('payroll admin cannot run finance reports', liab.status === 403, liab.json);
const early = await FIN.call('POST', '/reports/PAYROLL_LIABILITY', { format: 'CSV', parameters: { runId: run.id } });
check('finance reports need finalized payroll', early.status === 422 && early.json.reason === 'RUN_NOT_FINALIZED', early.json);
const pdfLabel = await ADMIN.call('POST', '/reports/PAYROLL_REGISTER', { format: 'CSV', parameters: { runId: run.id } });
check('payroll previews are allowed for payroll admins', pdfLabel.status === 201, pdfLabel.json);
for (const w of (await ADMIN.call('GET', `/payroll-runs/${run.id}/exceptions`)).json.data.filter(x => x.status === 'OPEN')) {
  await ADMIN.call('POST', `/payroll-exceptions/${w.id}/acknowledge`, { note: 'Known', version: w.version });
}
run = (await ADMIN.call('GET', `/payroll-runs/${run.id}`)).json.data;
run = (await ADMIN.call('POST', `/payroll-runs/${run.id}/submit`, { version: run.version })).json.data;
run = (await FIN.call('POST', `/payroll-runs/${run.id}/approve`, { version: run.version })).json.data;
run = (await ADMIN.call('POST', `/payroll-runs/${run.id}/finalize`, { version: run.version })).json.data;
const finLiab = await FIN.call('POST', '/reports/PAYROLL_LIABILITY', { format: 'CSV', parameters: { runId: run.id } });
const lcsv = text(await FIN.raw(`/reports/${finLiab.json.data.id}/download`));
check('finance runs payroll liability on final payroll', run.status === 'FINALIZED' && finLiab.status === 201 && finLiab.json.data.audience === 'FINANCE'
  && lcsv.includes('Net pay to employees'), [run.status, finLiab.json, lcsv.slice(0, 200)]);
const finMaster = await FIN.call('POST', '/reports/EMPLOYEE_MASTER', { format: 'CSV' });
check('finance cannot run HR reports', finMaster.status === 403, finMaster.json);
const forceAud = await ADMIN.call('POST', '/reports/PAYROLL_REGISTER', { format: 'CSV', audience: 'FINANCE', parameters: { runId: run.id } });
check('cannot claim an audience you lack', forceAud.status === 403, forceAud.json);

const team = await M.call('POST', '/reports/TEAM_HEADCOUNT', { format: 'CSV' });
const tc = text(await M.raw(`/reports/${team.json.data.id}/download`));
check('team report covers the whole reporting tree only', team.json.data.rowCount === 2 && tc.includes('Ann Rep') && tc.includes('Gus Rep') && !tc.includes('Ben') && !tc.includes('Max'), tc);
const teamAtt = await M.call('POST', '/reports/ATTENDANCE_SUMMARY', { format: 'CSV', parameters: { from: '2026-12-01', to: '2026-12-31' } });
check('team attendance limited to the team', teamAtt.json.data.audience === 'TEAM' && teamAtt.json.data.rowCount === 2, teamAtt.json);

const otherDl = await FIN.raw(`/reports/${master.json.data.id}/download`);
check('reports are private to the requester', otherDl.status === 404, otherDl.status);
const crossRun = await OTHER.call('POST', '/reports/PAYROLL_REGISTER', { format: 'CSV', parameters: { runId: run.id } });
const crossDl = await OTHER.raw(`/reports/${reg.json.data.id}/download`);
check('other company cannot report on this run', crossRun.status === 400 && crossDl.status === 404, [crossRun.json, crossDl.status]);
const mine = (await ADMIN.call('GET', '/reports')).json.data;
check('report history lists own jobs', mine.length >= 10 && mine.every(j => j.status === 'COMPLETED') && mine[0].name, mine.length);

const dA = (await ADMIN.call('GET', '/dashboard')).json.data;
check('admin dashboard has people, payroll and admin sections', dA.people && dA.people.active === 4 && dA.people.joinersThisMonth === 1
  && dA.payroll && dA.payroll.runStatus === 'FINALIZED' && dA.admin && dA.admin.activeMembers >= 4 && dA.finance && !dA.team, dA);
const dF = (await FIN.call('GET', '/dashboard')).json.data;
check('finance dashboard shows finance only', dF.finance && dF.finance.lastFinalizedPeriod === 'December 2026' && Number(dF.finance.lastNetPay) === Number(run.totalNet)
  && !dF.people && !dF.admin, dF);
const dM = (await M.call('GET', '/dashboard')).json.data;
check('manager dashboard shows team only', dM.team && dM.team.size === 2 && !dM.people && !dM.payroll && !dM.finance, dM);
const dE = (await A.call('GET', '/dashboard')).json.data;
check('employee company dashboard is empty', Object.keys(dE).join() === 'date', dE);
const sE = await A.call('GET', '/me/dashboard');
check('employee self dashboard', sE.status === 200 && sE.json.data.firstName === 'Ann' && sE.json.data.leave.length >= 1
  && sE.json.data.payslip && sE.json.data.payslip.period === 'December 2026' && sE.json.data.unreadNotifications >= 1, sE.json);
const sF = await FIN.call('GET', '/me/dashboard');
check('self dashboard works without an employee record', sF.status === 200 && sF.json.data.firstName == null && sF.json.data.payslip == null, sF.json);
done();
