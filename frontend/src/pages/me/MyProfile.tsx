import { useState } from 'react'
import { applySession, patch, post, put, type AuthResponse } from '../../lib/api'
import { useAuth } from '../../lib/auth'
import { useGet } from '../../lib/hooks'
import { date, label } from '../../lib/format'
import { bankFields, contactFields } from '../../lib/fields'
import type { BankAccount, Employee, SelfOnboarding } from '../../lib/types'
import { Badge, Card, Empty, Facts, Loadable, Loading, PageHeader } from '../../components/ui'
import { Form, FormModal, type FieldDef, type Values } from '../../components/FormModal'
import { Landmark } from 'lucide-react'

const personal: FieldDef[] = [
  { name: 'firstName', label: 'First name', required: true, maxLength: 50 },
  { name: 'lastName', label: 'Last name', required: true, maxLength: 50 },
  { name: 'dateOfBirth', label: 'Date of birth', type: 'date' },
  { name: 'taxId', label: 'Tax ID', maxLength: 20, hint: 'Stored encrypted.' },
]

function JoiningForm({ onboarding }: { onboarding: SelfOnboarding }) {
  const { reload } = useAuth()
  const own = [...personal, ...contactFields]
  return (
    <>
      <PageHeader title="Tell us about you" subtitle="HR checks these details, then sets your joining date and department." />
      {onboarding.reviewNote && <div className="card mb-6 border-warn/40 p-4 text-sm"><span className="text-warn">HR asked for changes:</span> {onboarding.reviewNote}</div>}
      <Card className="max-w-3xl">
        <Form
          fields={[...own, { name: 'withBank', label: 'Include bank details for my salary', type: 'checkbox' }, ...bankFields.map((f) => ({ ...f, show: (v: Values) => v.withBank === true }))]}
          initial={{ ...onboarding.profile, withBank: onboarding.state === 'NOT_STARTED' }}
          submitLabel="Send to HR"
          done="Sent to HR"
          onSubmit={async (p) => {
            const bankAccount = p.withBank ? Object.fromEntries(bankFields.map((f) => [f.name, p[f.name]])) : null
            const details = Object.fromEntries(own.map((f) => [f.name, p[f.name]]))
            await put('/me/onboarding', { ...details, bankAccount, version: onboarding.profile?.version })
            await reload()
          }}
        />
      </Card>
    </>
  )
}

function Security() {
  const [open, setOpen] = useState(false)
  return (
    <Card title="Password" action={<button className="btn btn-ghost" onClick={() => setOpen(true)}>Change password</button>}>
      <p className="text-sm text-muted">Changing it signs you out everywhere else.</p>
      {open && (
        <FormModal
          title="Change password"
          fields={[
            { name: 'currentPassword', label: 'Current password', type: 'password', required: true, wide: true },
            { name: 'newPassword', label: 'New password', type: 'password', required: true, wide: true, hint: 'At least 12 characters, using three of: lowercase, uppercase, numbers, symbols.' },
          ]}
          submitLabel="Change password"
          done="Password changed"
          onClose={() => setOpen(false)}
          onSubmit={async (_payload, values) => applySession(await post<AuthResponse>('/auth/change-password', values))}
        />
      )}
    </Card>
  )
}

function Profile() {
  const profile = useGet<Employee>('/me/profile')
  const banks = useGet<BankAccount[]>('/me/bank-accounts')
  const [edit, setEdit] = useState<'contact' | 'bank' | null>(null)
  const e = profile.data
  return (
    <Loadable q={profile}>
      {e && (
        <>
          <PageHeader title={e.fullName} subtitle={[e.designation?.name, e.department?.name, e.employeeCode].filter(Boolean).join(' · ')} />
          <div className="grid gap-4 lg:grid-cols-2">
            <Card title="Job">
              <Facts items={[['Work email', e.email], ['Status', <Badge status={e.employmentStatus} />], ['Employment', label(e.employmentType)], ['Joined', date(e.hireDate)], ['Reports to', e.reportingManager?.name], ['Location', e.location?.name]]} />
              <p className="mt-5 text-xs text-muted">HR keeps these up to date.</p>
            </Card>
            <Card title="Contact" action={e.employmentStatus !== 'TERMINATED' && <button className="btn btn-ghost" onClick={() => setEdit('contact')}>Edit</button>}>
              <Facts items={[['Phone', e.phone], ['Address', [e.addressLine1, e.addressLine2, e.city, e.state, e.postalCode, e.countryCode].filter(Boolean).join(', ')], ['Emergency contact', [e.emergencyContactName, e.emergencyContactRelationship].filter(Boolean).join(', ')], ['Emergency phone', e.emergencyContactPhone]]} />
            </Card>
            <Card title="Bank account" action={<button className="btn btn-ghost" onClick={() => setEdit('bank')}>Add account</button>}>
              <Loadable q={banks}>
                {banks.data?.length ? (
                  <ul className="space-y-4">
                    {banks.data.map((b) => (
                      <li key={b.id} className="flex items-start justify-between gap-4 text-sm">
                        <div><div>{b.bankName}</div><div className="num text-muted">{b.accountNumberMasked}</div>{b.rejectionReason && <div className="text-xs text-bad">{b.rejectionReason}</div>}</div>
                        <Badge status={b.status} />
                      </li>
                    ))}
                  </ul>
                ) : <Empty icon={Landmark} compact title="No bank account yet">Add one so your salary can be transferred.</Empty>}
              </Loadable>
              <p className="mt-5 text-xs text-muted">Payroll verifies a new account before using it. Until then, your salary goes to the account already verified.</p>
            </Card>
            <Security />
          </div>
          {edit === 'contact' && <FormModal title="Edit contact details" fields={contactFields} initial={e} done="Contact details saved" onClose={() => setEdit(null)} onSubmit={(p) => patch('/me/profile', { ...p, version: e.version })} />}
          {edit === 'bank' && <FormModal title="Add a bank account" fields={bankFields} submitLabel="Send for verification" done="Bank account sent for verification" onClose={() => setEdit(null)} onSubmit={(p) => post('/me/bank-accounts', p)} />}
        </>
      )}
    </Loadable>
  )
}

export function MyProfile() {
  const onboarding = useGet<SelfOnboarding>('/me/onboarding')
  if (onboarding.isLoading) return <Loading />
  const state = onboarding.data?.state
  if (onboarding.data && (state === 'NOT_STARTED' || state === 'CHANGES_REQUESTED')) return <JoiningForm onboarding={onboarding.data} />
  if (state === 'SUBMITTED') return <><PageHeader title="Your details are with HR" subtitle="You get full access once they approve your profile." /><Security /></>
  return <Profile />
}
