import { useState } from 'react'
import { Link, useNavigate } from 'react-router'
import { Check } from 'lucide-react'
import clsx from 'clsx'
import { post } from '../../lib/api'
import { useAct } from '../../lib/act'
import { useAuth } from '../../lib/auth'
import { useGet } from '../../lib/hooks'
import type { Onboarding } from '../../lib/types'
import { Card, Loadable, PageHeader } from '../../components/ui'
import { CompanyDetails, PayrollRules } from './CompanyForms'
import { Members } from './Members'
import { Departments } from './Organization'

const names: Record<string, string> = { COMPANY_DETAILS: 'Company details', PAYROLL_SETTINGS: 'Payroll settings', DEPARTMENTS: 'Departments', EMPLOYEES: 'People', ROLES: 'Roles', REVIEW: 'Review' }

function PeopleStep({ count }: { count: number }) {
  const { has } = useAuth()
  return (
    <Card title="People">
      <p className="max-w-prose text-sm text-muted">{count ? `${count} people are on record.` : 'Add people one at a time, or import a spreadsheet.'} {!has('employee:manage') && 'Adding people needs the HR role. You can give it to yourself or invite someone in the next step.'}</p>
      {has('employee:manage') && <div className="mt-5 flex gap-2"><Link className="btn btn-primary" to="/app/employees">Add people</Link>{has('employee:import') && <Link className="btn btn-ghost" to="/app/employees/import">Import a spreadsheet</Link>}</div>}
    </Card>
  )
}

function Review({ o }: { o: Onboarding }) {
  const rows: [string, number][] = [['Departments', o.counts.departments], ['People', o.counts.employees], ['Members', o.counts.members], ['Invitations waiting', o.counts.pendingInvitations]]
  return (
    <Card title="Review">
      <dl className="divide-y divide-line">{rows.map(([k, v]) => <div key={k} className="flex justify-between py-3 text-sm"><dt className="text-muted">{k}</dt><dd className="num">{v}</dd></div>)}</dl>
      <p className={clsx('mt-5 text-sm', o.payrollReady ? 'text-good' : 'text-warn')}>{o.payrollReady ? 'You can run payroll once people have salaries.' : 'Company details and active payroll settings are needed before you can run payroll.'}</p>
    </Card>
  )
}

export function Setup() {
  const { reload } = useAuth()
  const navigate = useNavigate()
  const { act, busy } = useAct()
  const onboarding = useGet<Onboarding>('/company/onboarding')
  const [chosen, setChosen] = useState<string | null>(null)
  const o = onboarding.data
  const steps = o?.steps ?? []
  const step = chosen ?? steps.find((s) => !s.completed)?.step ?? 'REVIEW'
  const index = steps.findIndex((s) => s.step === step)
  const current = steps[index]
  const next = () => setChosen(steps[Math.min(index + 1, steps.length - 1)].step)
  const finish = () =>
    act(async () => {
      await post('/company/onboarding/finish')
      await reload()
      navigate('/app')
    }, 'Setup finished')
  return (
    <>
      <PageHeader title="Set up your company" subtitle="Your progress is saved. You can leave and come back." />
      <Loadable q={onboarding}>
        {o && current && (
          <div className="grid items-start gap-6 lg:grid-cols-[14rem_1fr]">
            <ol className="flex gap-1 overflow-x-auto lg:flex-col">
              {steps.map((s, i) => (
                <li key={s.step}>
                  <button className={clsx('flex min-h-10 w-full cursor-pointer items-center gap-3 whitespace-nowrap rounded-sm px-3 text-left text-sm transition-colors', s.step === step ? 'bg-raised text-ink' : 'text-muted hover:text-ink')} aria-current={s.step === step ? 'step' : undefined} onClick={() => setChosen(s.step)}>
                    <span className={clsx('num flex h-5 w-5 items-center justify-center rounded-full border text-xs', s.completed ? 'border-good text-good' : 'border-line')}>{s.completed ? <Check className="h-3 w-3" aria-label="Done" /> : i + 1}</span>
                    {names[s.step]}
                  </button>
                </li>
              ))}
            </ol>
            <div className="min-w-0">
              {step === 'COMPANY_DETAILS' && <CompanyDetails onDone={next} />}
              {step === 'PAYROLL_SETTINGS' && <PayrollRules onDone={next} />}
              {step === 'DEPARTMENTS' && <Departments />}
              {step === 'EMPLOYEES' && <PeopleStep count={o.counts.employees} />}
              {step === 'ROLES' && <Members />}
              {step === 'REVIEW' && <Review o={o} />}
              <div className="mt-6 flex justify-end gap-2">
                {current.skippable && <button className="btn btn-primary" disabled={busy} onClick={() => act(async () => { if (!current.completed) await post(`/company/onboarding/steps/${step}/complete`); next() })}>Continue</button>}
                {step === 'REVIEW' && o.status !== 'COMPLETED' && <button className="btn btn-primary" disabled={busy || !o.payrollReady} onClick={finish}>Finish setup</button>}
                {step === 'REVIEW' && o.status === 'COMPLETED' && <Link className="btn btn-primary" to="/app">Go to dashboard</Link>}
              </div>
            </div>
          </div>
        )}
      </Loadable>
    </>
  )
}
