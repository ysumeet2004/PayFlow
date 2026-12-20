import { Session, check, done } from './lib.mjs';
const stamp = Date.now();
const pw = 'Str0ng!Passphrase#' + (stamp % 1000);
const A = new Session();
const reg = await A.call('POST', '/auth/register', { fullName: 'Mira Shah', email: `mira.${stamp}@example.test`, password: pw, companyName: 'Acme Payroll ' + stamp });
check('register', reg.status === 201, reg.json);
const B = new Session();
await B.call('POST', '/auth/register', { fullName: 'Omar Ali', email: `omar.${stamp}@example.test`, password: pw, companyName: 'Other Co ' + stamp });

let ob = await A.call('GET', '/company/onboarding');
check('onboarding starts at COMPANY_DETAILS', ob.status === 200 && ob.json.data.currentStep === 'COMPANY_DETAILS' && !ob.json.data.payrollReady, ob.json);
const early = await A.call('POST', '/company/onboarding/finish');
check('finish blocked until required steps', early.status === 422 && early.json.reason === 'ONBOARDING_INCOMPLETE', early.json);
const skipReq = await A.call('POST', '/company/onboarding/steps/PAYROLL_SETTINGS/complete');
check('required step cannot be skipped', skipReq.status === 422 && skipReq.json.reason === 'STEP_NOT_SKIPPABLE', skipReq.json);
const badStep = await A.call('POST', '/company/onboarding/steps/NOPE/complete');
check('unknown step 400', badStep.status === 400, badStep.json);

const company = await A.call('GET', '/company');
const details = { displayName: 'Acme Payroll', legalName: 'Acme Payroll Private Limited', industry: 'Software', sizeBand: '11-50',
  countryCode: 'IN', currency: 'INR', timezone: 'Asia/Kolkata', financialYearStartMonth: 4, addressLine1: '12 MG Road',
  city: 'Bengaluru', state: 'Karnataka', postalCode: '560001', registrationNumber: 'U72900KA2020PTC000001', version: company.json.data.version };
const badTz = await A.call('PUT', '/company', { ...details, timezone: 'Mars/Olympus' });
check('invalid timezone 400', badTz.status === 400 && badTz.json.errors?.[0]?.field === 'timezone', badTz.json);
const badCur = await A.call('PUT', '/company', { ...details, currency: 'XQQ' });
check('invalid currency 400', badCur.status === 400 && badCur.json.errors?.[0]?.field === 'currency', badCur.json);
const saved = await A.call('PUT', '/company', details);
check('company details saved', saved.status === 200 && saved.json.data.legalName === details.legalName, saved.json);
check('COMPANY_DETAILS completed, next PAYROLL_SETTINGS', saved.json.data.onboardingCompletedSteps.includes('COMPANY_DETAILS') && saved.json.data.onboardingStep === 'PAYROLL_SETTINGS', saved.json.data);
const stale = await A.call('PUT', '/company', details);
check('stale version 409', stale.status === 409 && stale.json.reason === 'STALE_UPDATE', stale.json);

let ps = await A.call('GET', '/payroll-settings');
check('seeded draft settings exist', ps.status === 200 && ps.json.data.draft && !ps.json.data.active, ps.json);
const draft = ps.json.data.draft;
const settings = { effectiveFrom: draft.effectiveFrom, payDayRule: 'FIXED_DAY', payDay: 28, cutoffDayOffset: 3, prorationBasis: 'WORKING_DAYS',
  standardMinutesPerDay: 480, overtimeEnabled: true, overtimeMultiplier: 1.5, overtimeBaseComponentCode: 'BASIC', netRounding: 'NEAREST_1',
  separationOfDuties: true, publishPayslipsOn: 'FINALIZATION', missingAttendancePolicy: 'PRESENT',
  workingDays: ['MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY', 'SATURDAY'], version: draft.version };
const notFirst = await A.call('PUT', '/payroll-settings/draft', { ...settings, effectiveFrom: draft.effectiveFrom.slice(0, 8) + '15' });
check('effectiveFrom must be first of month', notFirst.status === 400, notFirst.json);
const noPayDay = await A.call('PUT', '/payroll-settings/draft', { ...settings, payDay: null });
check('FIXED_DAY requires payDay', noPayDay.status === 400, noPayDay.json);
const noVersion = await A.call('PUT', '/payroll-settings/draft', { ...settings, version: null });
check('draft update requires version', noVersion.status === 400, noVersion.json);
ps = await A.call('PUT', '/payroll-settings/draft', settings);
check('draft saved', ps.status === 200 && ps.json.data.draft.payDay === 28 && ps.json.data.draft.workingDays.length === 6, ps.json);
const staleDraft = await A.call('PUT', '/payroll-settings/draft', settings);
check('stale draft 409', staleDraft.status === 409, staleDraft.json);
const staleActivate = await A.call('POST', '/payroll-settings/draft/activate', { version: settings.version });
check('activate with stale version 409', staleActivate.status === 409, staleActivate.json);
const act = await A.call('POST', '/payroll-settings/draft/activate', { version: ps.json.data.draft.version });
check('activated', act.status === 200 && act.json.data.active?.status === 'ACTIVE' && !act.json.data.draft, act.json);

const crossRead = await B.call('GET', '/payroll-settings');
check('other tenant sees its own settings only', crossRead.json.data.active === null || crossRead.json.data.active === undefined, crossRead.json.data);

const d1 = await A.call('POST', '/departments', { name: 'Engineering', code: 'eng', description: 'Builds the product' });
check('department created, code uppercased', d1.status === 201 && d1.json.data.code === 'ENG', d1.json);
const d2 = await A.call('POST', '/departments', { name: 'Platform', code: 'PLT', parentId: d1.json.data.id });
check('child department', d2.status === 201 && d2.json.data.parentName === 'Engineering', d2.json);
const dupName = await A.call('POST', '/departments', { name: 'engineering' });
check('duplicate name case-insensitive 409', dupName.status === 409, dupName.json);
const cycle = await A.call('PUT', `/departments/${d1.json.data.id}`, { name: 'Engineering', code: 'ENG', parentId: d2.json.data.id, version: d1.json.data.version });
check('department cycle rejected', cycle.status === 422 && cycle.json.reason === 'DEPARTMENT_CYCLE', cycle.json);
const archParent = await A.call('POST', `/departments/${d1.json.data.id}/archive`);
check('archive with active child blocked', archParent.status === 409 && archParent.json.reason === 'DEPARTMENT_HAS_CHILDREN', archParent.json);
const crossDept = await B.call('GET', `/departments/${d1.json.data.id}`);
check('other tenant cannot read department (404)', crossDept.status === 404, crossDept.json);
const crossUpd = await B.call('PUT', `/departments/${d1.json.data.id}`, { name: 'Hacked', version: 0 });
check('other tenant cannot update department (404)', crossUpd.status === 404, crossUpd.json);
const crossParent = await B.call('POST', '/departments', { name: 'Sneaky', parentId: d1.json.data.id });
check('other tenant cannot reference department', crossParent.status === 400, crossParent.json);
const list = await A.call('GET', '/departments?sort=name,desc&size=1');
check('paged list', list.status === 200 && list.json.data.length === 1 && list.json.meta.totalElements === 2 && list.json.data[0].name === 'Platform', list.json);
const badSort = await A.call('GET', '/departments?sort=password');
check('unsupported sort 400', badSort.status === 400, badSort.json);

await A.call('POST', '/company/onboarding/steps/DEPARTMENTS/complete');
await A.call('POST', '/company/onboarding/steps/EMPLOYEES/complete');
ob = await A.call('POST', '/company/onboarding/steps/ROLES/complete');
check('optional steps completed, at REVIEW', ob.json.data.currentStep === 'REVIEW' && ob.json.data.payrollReady, ob.json);
const fin = await A.call('POST', '/company/onboarding/finish');
check('onboarding finished', fin.status === 200 && fin.json.data.status === 'COMPLETED', fin.json);
const me = await A.call('GET', '/auth/me');
check('me reflects completion', me.json.data.activeCompany.onboardingStatus === 'COMPLETED', me.json.data.activeCompany);
const bWrite = await B.call('PUT', '/company', { ...details, version: 0 });
check('B editing own company does not touch A', bWrite.status === 409 || bWrite.status === 200, bWrite.json);
const aAgain = await A.call('GET', '/company');
check('A company untouched by B', aAgain.json.data.legalName === details.legalName, aAgain.json.data);
done();
