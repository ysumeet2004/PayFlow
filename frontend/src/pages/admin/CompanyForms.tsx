import { useState } from 'react'
import { del, post, put } from '../../lib/api'
import { useAct } from '../../lib/act'
import { useAuth } from '../../lib/auth'
import { useGet } from '../../lib/hooks'
import { timezoneOptions, weekdayOptions } from '../../lib/fields'
import { date, duration, label, number, thisMonth } from '../../lib/format'
import type { Company, PayrollSettings, PayrollSettingsOverview } from '../../lib/types'
import { Badge, Card, Empty, Facts, Loadable, Loading, Table } from '../../components/ui'
import { Form, FormModal, type FieldDef } from '../../components/FormModal'
import { SlidersHorizontal } from 'lucide-react'

const months = Array.from({ length: 12 }, (_, i) => ({ value: String(i + 1), label: new Date(Date.UTC(2000, i, 1)).toLocaleDateString('en-GB', { month: 'long', timeZone: 'UTC' }) }))

const companyFields: FieldDef[] = [
  { name: 'displayName', label: 'Company name', required: true, maxLength: 160 },
  { name: 'legalName', label: 'Legal name', required: true, maxLength: 200 },
  { name: 'industry', label: 'Industry', maxLength: 80 },
  { name: 'sizeBand', label: 'People', type: 'select', options: ['1-10', '11-50', '51-200', '201-500', '501-1000', '1000+'].map((value) => ({ value, label: value })) },
  { name: 'countryCode', label: 'Country code', required: true, maxLength: 2, hint: 'Two capital letters, such as IN' },
  { name: 'currency', label: 'Currency', required: true, maxLength: 3, hint: 'Three capital letters, such as INR' },
  { name: 'timezone', label: 'Time zone', type: 'select', required: true, options: timezoneOptions },
  { name: 'financialYearStartMonth', label: 'Financial year starts in', type: 'select', required: true, options: months },
  { name: 'registrationNumber', label: 'Registration number', maxLength: 60 },
  { name: 'addressLine1', label: 'Address', maxLength: 200 },
  { name: 'addressLine2', label: 'Address line 2', maxLength: 200 },
  { name: 'city', label: 'City', maxLength: 100 },
  { name: 'state', label: 'State', maxLength: 100 },
  { name: 'postalCode', label: 'Postal code', maxLength: 20 },
]

export function CompanyDetails({ onDone }: { onDone?: () => void }) {
  const { has, reload } = useAuth()
  const company = useGet<Company>(has('company:read') && '/company', true)
  const c = company.isFetchedAfterMount ? company.data : undefined
  const [saves, setSaves] = useState(0)
  return (
    <Loadable q={company}>
      {!c && <Loading />}
      {c && (has('company:update') ? (
        <Card title="Company details">
          <Form
            key={saves}
            fields={companyFields}
            initial={c}
            submitLabel={onDone ? 'Save and continue' : 'Save details'}
            done="Company details saved"
            onDone={onDone}
            onSubmit={async (p) => {
              await put('/company', { ...p, financialYearStartMonth: Number(p.financialYearStartMonth), version: c.version })
              await reload().catch(() => undefined)
              await company.refetch()
              setSaves((n) => n + 1)
            }}
          />
        </Card>
      ) : <Card title="Company details"><Facts items={[['Name', c.displayName], ['Legal name', c.legalName], ['Currency', c.currency], ['Time zone', c.timezone]]} /></Card>)}
    </Loadable>
  )
}

const payDayRules = [{ value: 'LAST_WORKING_DAY', label: 'Last working day' }, { value: 'LAST_DAY', label: 'Last day of the month' }, { value: 'FIXED_DAY', label: 'The same date each month' }]
const bases = [{ value: 'CALENDAR_DAYS', label: 'Calendar days' }, { value: 'WORKING_DAYS', label: 'Working days' }, { value: 'FIXED_30', label: 'Always 30 days' }]
const roundings = [{ value: 'NEAREST_1', label: 'Nearest whole unit' }, { value: 'NONE', label: 'No rounding' }]
const publishing = [{ value: 'FINALIZATION', label: 'When payroll is finalized' }, { value: 'PAYMENT_COMPLETION', label: 'When the salary is paid' }]
const missing = [{ value: 'PRESENT', label: 'Counts as present' }, { value: 'ABSENT', label: 'Counts as absent, unpaid' }]

const settingsFields: FieldDef[] = [
  { name: 'effectiveFrom', label: 'Applies from', type: 'date', required: true, hint: 'The first of a month' },
  { name: 'payDayRule', label: 'Pay day', type: 'select', required: true, options: payDayRules },
  { name: 'payDay', label: 'Date of the month', type: 'int', required: true, min: 1, max: 28, show: (v) => v.payDayRule === 'FIXED_DAY' },
  { name: 'cutoffDayOffset', label: 'Stop counting attendance, days before month end', type: 'int', required: true, min: 0, max: 15 },
  { name: 'prorationBasis', label: 'A day of pay is worked out from', type: 'select', required: true, options: bases },
  { name: 'standardMinutesPerDay', label: 'Minutes in a working day', type: 'int', required: true, min: 60, max: 1440 },
  { name: 'missingAttendancePolicy', label: 'A working day with no attendance', type: 'select', required: true, options: missing },
  { name: 'netRounding', label: 'Round net pay', type: 'select', required: true, options: roundings },
  { name: 'publishPayslipsOn', label: 'Publish payslips', type: 'select', required: true, options: publishing },
  { name: 'workingDays', label: 'Working days', type: 'checks', options: weekdayOptions },
  { name: 'overtimeEnabled', label: 'Pay overtime', type: 'checkbox' },
  { name: 'overtimeMultiplier', label: 'Overtime rate, times normal pay', type: 'decimal', required: true, show: (v) => v.overtimeEnabled === true },
  { name: 'overtimeBaseComponentCode', label: 'Overtime is based on component', required: true, maxLength: 20, show: (v) => v.overtimeEnabled === true },
  { name: 'separationOfDuties', label: 'Require a second person to approve', type: 'checkbox', hint: 'Whoever prepares payroll or payments cannot also approve them' },
]

const named = (list: { value: string; label: string }[], value: string) => list.find((o) => o.value === value)?.label ?? label(value)

function SettingsFacts({ s }: { s: PayrollSettings }) {
  return (
    <Facts
      items={[
        ['Applies from', date(s.effectiveFrom)],
        ['Pay day', s.payDayRule === 'FIXED_DAY' ? `Day ${s.payDay} of the month` : named(payDayRules, s.payDayRule)],
        ['Attendance stops', s.cutoffDayOffset ? `${s.cutoffDayOffset} days before month end` : 'At month end'],
        ['A day of pay is worked out from', named(bases, s.prorationBasis)],
        ['Working days', s.workingDays.map((d) => weekdayOptions.find((o) => o.value === d)?.label).join(', ')],
        ['Working day', duration(s.standardMinutesPerDay)],
        ['Missing attendance', named(missing, s.missingAttendancePolicy)],
        ['Overtime', s.overtimeEnabled ? `${number(s.overtimeMultiplier, 2)} times ${s.overtimeBaseComponentCode}` : 'Not paid'],
        ['Round net pay', named(roundings, s.netRounding)],
        ['Publish payslips', named(publishing, s.publishPayslipsOn)],
        ['Second person approves', s.separationOfDuties ? 'Required' : 'Not required'],
      ]}
    />
  )
}

export function PayrollRules({ onDone }: { onDone?: () => void }) {
  const manage = useAuth().has('payroll_settings:manage')
  const { act, busy } = useAct()
  const settings = useGet<PayrollSettingsOverview>('/payroll-settings')
  const [editing, setEditing] = useState(false)
  const { active, draft, history } = settings.data ?? {}
  const base = draft ?? active
  const retired = (history ?? []).filter((h) => h.status === 'RETIRED')
  return (
    <Loadable q={settings}>
      <div className="space-y-6">
        {draft && (
          <Card
            title="Draft"
            action={
              manage && (
                <div className="flex flex-wrap gap-2">
                  {active && <button className="btn btn-danger" disabled={busy} onClick={() => act(() => del('/payroll-settings/draft'), 'Draft discarded')}>Discard</button>}
                  <button className="btn btn-ghost" onClick={() => setEditing(true)}>Edit</button>
                  <button className="btn btn-primary" disabled={busy} onClick={() => act(async () => { await post('/payroll-settings/draft/activate', { version: draft.version }); onDone?.() }, 'Payroll settings are active')}>Activate</button>
                </div>
              )
            }
          >
            <SettingsFacts s={draft} />
          </Card>
        )}
        {active && <Card title="In use" action={manage && !draft && <button className="btn btn-primary" onClick={() => setEditing(true)}>Draft a change</button>}><SettingsFacts s={active} /></Card>}
        {!active && !draft && <Empty icon={SlidersHorizontal} title="No payroll settings yet" action={manage && <button className="btn btn-primary" onClick={() => setEditing(true)}>Set them up</button>}>Pay day, working days and rounding decide how every payroll is calculated.</Empty>}
        {retired.length > 0 && <Card title="Earlier settings"><Table rows={retired} rowKey={(h) => h.id} columns={[{ key: 'v', header: 'Version', cell: (h) => h.versionNo }, { key: 'f', header: 'Applied from', cell: (h) => date(h.effectiveFrom) }, { key: 's', header: 'Status', cell: (h) => <Badge status={h.status} /> }]} /></Card>}
        {editing && (
          <FormModal
            title={draft ? 'Edit draft settings' : 'Draft new settings'}
            wide
            intro={active && 'These take over from the date you choose. Months already run keep the settings they used.'}
            fields={settingsFields}
            initial={draft ?? { payDayRule: 'LAST_WORKING_DAY', cutoffDayOffset: 0, prorationBasis: 'CALENDAR_DAYS', standardMinutesPerDay: 480, missingAttendancePolicy: 'PRESENT', netRounding: 'NEAREST_1', publishPayslipsOn: 'FINALIZATION', workingDays: weekdayOptions.slice(0, 5).map((d) => d.value), separationOfDuties: true, ...active, effectiveFrom: active ? '' : thisMonth() + '-01' }}
            submitLabel="Save draft"
            done="Draft saved. Activate it to use it."
            onClose={() => setEditing(false)}
            onSubmit={(p) => put('/payroll-settings/draft', { ...p, overtimeMultiplier: p.overtimeMultiplier ?? base?.overtimeMultiplier ?? '1.5', overtimeBaseComponentCode: p.overtimeBaseComponentCode ?? base?.overtimeBaseComponentCode ?? 'BASIC', version: draft?.version })}
          />
        )}
      </div>
    </Loadable>
  )
}
