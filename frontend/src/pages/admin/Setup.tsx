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

const guide: Record<string, { photo: string; alt: string; why: string; minutes: number }> = {
  COMPANY_DETAILS: { photo: 'company', alt: 'A bright desk by tall office windows', why: 'Your legal name and address appear on every payslip and bank file.', minutes: 2 },
  PAYROLL_SETTINGS: { photo: 'payroll', alt: 'Tax forms and a calculator on a desk', why: 'Pay day, working days and rounding decide how each month is worked out. You can change them later.', minutes: 3 },
  DEPARTMENTS: { photo: 'departments', alt: 'A team planning with sticky notes', why: 'Group people the way your company works. Reports and team views follow these groups.', minutes: 1 },
  EMPLOYEES: { photo: 'people', alt: 'Two coworkers looking at a laptop together', why: 'Add your team one at a time or from a spreadsheet. Everyone can later sign in to see their own payslips.', minutes: 3 },
  ROLES: { photo: 'roles', alt: 'Two people shaking hands in an office', why: 'Give HR, payroll and finance their own access. Whoever prepares a payroll can never approve it.', minutes: 2 },
  REVIEW: { photo: 'review', alt: 'Two colleagues giving a high five', why: 'Check that everything is in place, then finish setup to open your dashboard.', minutes: 1 },
}

function StepBanner({ step, index, total }: { step: string; index: number; total: number }) {
  const g = guide[step]
  if (!g) return null
  return (
    <section className="card mb-6 grid overflow-hidden md:grid-cols-[minmax(0,1fr)_minmax(0,1.05fr)]">
      <div className="flex flex-col justify-center p-6 md:p-8">
        <p className="text-xs uppercase tracking-[0.16em] text-muted">Step {index + 1} of {total} · about {g.minutes} min</p>
        <h2 className="mt-2 text-2xl text-ink md:text-3xl">{names[step]}</h2>
        <p className="mt-3 max-w-prose text-sm text-muted">{g.why}</p>
      </div>
      <div className="relative h-40 overflow-hidden md:h-auto md:min-h-56">
        <img key={step} src={`/assets/img/onboarding/${g.photo}.jpg`} alt={g.alt} className="photo-in absolute inset-0 h-full w-full object-cover" />
        <div className="absolute inset-0 hidden bg-[linear-gradient(90deg,var(--color-surface)_0%,transparent_28%)] md:block" />
      </div>
    </section>
  )
}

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
  const done = steps.filter((s) => s.completed).length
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
            <div className="min-w-0">
            <div className="mb-4 px-3">
              <div className="flex items-baseline justify-between text-xs text-muted"><span>Progress</span><span className="num">{done} of {steps.length}</span></div>
              <div className="mt-2 h-1.5 overflow-hidden rounded-full bg-raised" role="progressbar" aria-valuemin={0} aria-valuemax={steps.length} aria-valuenow={done} aria-label="Setup progress">
                <div className="h-full rounded-full bg-accent transition-[width] duration-500" style={{ width: `${(done / Math.max(steps.length, 1)) * 100}%` }} />
              </div>
            </div>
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
            </div>
            <div className="min-w-0">
              <StepBanner step={step} index={index} total={steps.length} />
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
