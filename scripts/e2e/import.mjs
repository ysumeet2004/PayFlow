import { Session, check, done } from './lib.mjs';
const stamp = Date.now();
const pw = 'Str0ng!Passphrase#' + (stamp % 1000);
const mail = (n) => `${n}.${stamp}@example.test`;

const ADMIN = new Session();
await ADMIN.call('POST', '/auth/register', { fullName: 'Ivy Importer', email: mail('ivy'), password: pw, companyName: 'Import Co ' + stamp });
const OTHER = new Session();
await OTHER.call('POST', '/auth/register', { fullName: 'Oto Other', email: mail('oto'), password: pw, companyName: 'Other Import ' + stamp });
for (const S of [ADMIN, OTHER]) {
  const me = (await S.call('GET', '/memberships')).json.data[0];
  await S.call('PUT', `/memberships/${me.id}/roles`, { roleCodes: ['COMPANY_ADMIN', 'HR', 'PAYROLL_ADMIN'], version: me.version });
  await S.call('POST', '/auth/refresh');
}
await ADMIN.call('POST', '/departments', { name: 'Engineering', code: 'ENG' });
await ADMIN.call('POST', '/employees', { employmentType: 'FULL_TIME', hireDate: '2025-04-01', firstName: 'Eve', lastName: 'Existing', email: mail('eve') });

const tcsv = await ADMIN.raw('/employees/import/template?format=csv');
const tcsvText = new TextDecoder().decode(tcsv.bytes);
check('csv template download', tcsv.status === 200 && tcsvText.startsWith('employee_code,first_name,last_name,email') && tcsv.headers.get('content-disposition').includes('attachment'), tcsvText.slice(0, 80));
const txlsx = await ADMIN.raw('/employees/import/template?format=xlsx');
check('xlsx template is a zip workbook', txlsx.status === 200 && txlsx.bytes[0] === 0x50 && txlsx.bytes[1] === 0x4b, txlsx.status);

const badExt = await ADMIN.upload('/employees/import/preview', 'people.txt', 'a,b');
check('unsupported extension rejected', badExt.status === 400, badExt.json);
const fakeCsv = await ADMIN.upload('/employees/import/preview', 'people.csv', txlsx.bytes);
check('workbook disguised as csv rejected', fakeCsv.status === 400, fakeCsv.json);
const noHeader = await ADMIN.upload('/employees/import/preview', 'people.csv', 'name,mail\nA,b@c.d\n');
check('missing required headers rejected', noHeader.status === 400, noHeader.json);

const csv = [
  'employee_code,first_name,last_name,email,hire_date,department,manager_code,monthly_ctc,employment_type,date_of_birth',
  `LEAD1,Lena,Lead,${mail('lena')},2026-05-04,ENG,,150000,FULL_TIME,1988-02-10`,
  `DEV1,Dev,One,${mail('dev1')},04/05/2026,Engineering,LEAD1,"80,000",,`,
  `DEV2,Dev,Two,${mail('dev2')},2026-05-11,,DEV3,70000,part time,`,
  `DEV3,Dev,Three,${mail('dev3')},2026-05-11,,LEAD1,,CONTRACT,`,
  `BAD1,X,Bad,not-an-email,2026-13-01,Unknown Dept,,abc,ROBOT,2020-01-01`,
  `DUP,Dup,Email,${mail('dev1').toUpperCase()},2026-05-11,,,,,`,
  `CYC1,Cy,One,${mail('c1')},2026-05-11,,CYC2,,,`,
  `CYC2,Cy,Two,${mail('c2')},2026-05-11,,CYC1,,,`,
  `ORPH,Or,Phan,${mail('orph')},2026-05-11,,BAD1,,,`,
  `EXIST,Ex,Isting,${mail('eve')},2026-05-11,,,,,`,
  `LOW,Lo,Wage,${mail('low')},2026-05-11,,,100,,`,
].join('\r\n');
const pv = await ADMIN.upload('/employees/import/preview', 'people.csv', '\uFEFF' + csv);
const b = pv.json?.data;
check('preview counts', pv.status === 201 && b.status === 'PREVIEWED' && b.receivedCount === 11 && b.validCount === 4 && b.invalidCount === 7, b && [b.receivedCount, b.validCount, b.invalidCount, b.rows.filter(r => !r.valid).map(r => [r.rowNumber, r.errors])]);
const errs = (n) => (b.rows.find(r => r.rowNumber === n)?.errors ?? []).map(e => e.field);
check('row 5 reports every bad field', ['first_name', 'email', 'hire_date', 'department', 'monthly_ctc', 'employment_type', 'date_of_birth'].every(f => errs(5).includes(f)), errs(5));
check('duplicate email inside file', errs(6).includes('email') && b.rows[5].errors[0].message.includes('row 2'), b.rows[5].errors);
check('reporting cycle inside file', errs(7).includes('manager_code') && errs(8).includes('manager_code'), [b.rows[6].errors, b.rows[7].errors]);
check('manager row with errors blocks dependant', errs(9).includes('manager_code'), b.rows[8].errors);
check('existing employee email flagged', errs(10).includes('email'), b.rows[9].errors);
check('salary below fixed components flagged', errs(11).includes('monthly_ctc'), b.rows[10].errors);
check('grouped amount normalised', b.rows[1].data.monthly_ctc === '80000', b.rows[1].data);

const strict = await ADMIN.call('POST', `/employees/import/${b.id}/confirm`, { skipInvalid: false });
check('confirm without skip blocked by errors', strict.status === 422 && strict.json.reason === 'IMPORT_HAS_ERRORS', strict.json);
const stale = await ADMIN.call('PATCH', `/employees/import/${b.id}/rows/6`, { data: { email: mail('dup') }, version: b.version - 1 });
check('row edit needs current version', stale.status === 409, stale.json);
const unknownCol = await ADMIN.call('PATCH', `/employees/import/${b.id}/rows/6`, { data: { salary_secret: '1' }, version: b.version });
check('row edit rejects unknown columns', unknownCol.status === 400, unknownCol.json);
const fix = await ADMIN.call('PATCH', `/employees/import/${b.id}/rows/6`, { data: { email: mail('dup'), employee_code: '' }, version: b.version });
check('row edit revalidates batch', fix.status === 200 && fix.json.data.validCount === 5 && fix.json.data.rows[5].valid, fix.json?.data?.rows?.[5]);

const xGet = await OTHER.call('GET', `/employees/import/${b.id}`);
const xConfirm = await OTHER.call('POST', `/employees/import/${b.id}/confirm`, { skipInvalid: true });
check('other tenant cannot see or confirm batch', xGet.status === 404 && xConfirm.status === 404, [xGet.json, xConfirm.json]);

const ok = await ADMIN.call('POST', `/employees/import/${b.id}/confirm`, { skipInvalid: true });
const res = ok.json?.data;
check('confirm creates valid rows', ok.status === 200 && res.status === 'CONFIRMED' && res.createdCount === 5 && res.skippedCount === 6, res && [res.status, res.createdCount, res.skippedCount]);
const again = await ADMIN.call('POST', `/employees/import/${b.id}/confirm`, { skipInvalid: true });
check('confirm is idempotent', again.status === 200 && again.json.data.createdCount === 5 && again.json.data.confirmedAt === res.confirmedAt, again.json);
const idOf = (n) => res.rows.find(r => r.rowNumber === n).employeeId;
const lead = await ADMIN.call('GET', `/employees/${idOf(1)}`);
check('code from file kept and department matched by code', lead.json.data.employeeCode === 'LEAD1' && lead.json.data.department?.name === 'Engineering', lead.json.data);
const dev1 = await ADMIN.call('GET', `/employees/${idOf(2)}`);
check('DD/MM date parsed and manager resolved', dev1.json.data.hireDate === '2026-05-04' && dev1.json.data.reportingManager?.name === 'Lena Lead', dev1.json.data);
const dev2 = await ADMIN.call('GET', `/employees/${idOf(3)}`);
check('manager defined later in file resolved', dev2.json.data.reportingManager?.name === 'Dev Three', dev2.json.data.reportingManager);
check('employment type normalised', dev2.json.data.employmentType === 'PART_TIME', dev2.json.data.employmentType);
const dup = await ADMIN.call('GET', `/employees/${idOf(6)}`);
check('blank code gets generated code', /^EMP-\d{5}$/.test(dup.json.data.employeeCode), dup.json.data.employeeCode);
const sal = await ADMIN.call('GET', `/employees/${idOf(1)}/salary`);
check('salary assignment created from monthly ctc', sal.json.data.length === 1 && sal.json.data[0].annualCtc === '1800000.00' && sal.json.data[0].reason === 'IMPORT', sal.json);
const noSal = await ADMIN.call('GET', `/employees/${idOf(4)}/salary`);
check('no salary column means no assignment', noSal.json.data.length === 0, noSal.json);
const cancel = await ADMIN.call('POST', `/employees/import/${b.id}/cancel`, { version: res.version });
check('confirmed import cannot be cancelled', cancel.status === 409, cancel.json);

const xl = await ADMIN.upload('/employees/import/preview', 'template.xlsx', txlsx.bytes, 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet');
const xr = xl.json?.data?.rows?.[0];
check('xlsx preview parses sample row', xl.status === 201 && xl.json.data.format === 'XLSX' && xr.data.first_name === 'Asha' && xr.errors.some(e => e.field === 'designation'), xl.json);
const xc = await ADMIN.call('POST', `/employees/import/${xl.json.data.id}/cancel`, { version: xl.json.data.version });
const xAfter = await ADMIN.call('POST', `/employees/import/${xl.json.data.id}/confirm`, { skipInvalid: true });
check('cancelled import cannot be confirmed', xc.status === 200 && xAfter.status === 409, [xc.json, xAfter.json]);
const list = await ADMIN.call('GET', '/employees/import');
check('batch list', list.status === 200 && list.json.data.length === 2 && list.json.data.every(x => x.rows.length === 0), list.json);
const hrInv = await ADMIN.call('POST', '/invitations', { email: mail('hal'), fullName: 'Hal HR', roleCodes: ['HR'] });
const HR = new Session();
await HR.call('POST', '/invitations/accept', { token: hrInv.json.data.inviteUrl.split('/invite/')[1], fullName: 'Hal HR', password: pw });
const hrCsv = 'first_name,last_name,email,hire_date,monthly_ctc\n' + `Har,One,${mail('har1')},2026-05-04,90000\nHar,Two,${mail('har2')},2026-05-04,\n`;
const hrPv = await HR.upload('/employees/import/preview', 'hr.csv', hrCsv);
check('HR import cannot set salary', hrPv.status === 201 && hrPv.json.data.validCount === 1 && hrPv.json.data.rows[0].errors[0].field === 'monthly_ctc', hrPv.json);
const hrOk = await HR.call('POST', `/employees/import/${hrPv.json.data.id}/confirm`, { skipInvalid: true });
check('HR import without salary succeeds', hrOk.status === 200 && hrOk.json.data.createdCount === 1, hrOk.json);
done();
