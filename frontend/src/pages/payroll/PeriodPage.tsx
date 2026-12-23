import { useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router'
import { del, post, put } from '../../lib/api'
import { useAct } from '../../lib/act'
import { useAuth } from '../../lib/auth'
import { useEmployeeOptions, useGet } from '../../lib/hooks'
import { date, label, money, number } from '../../lib/format'
import type { PayrollInput, Period, Readiness, Run } from '../../lib/types'
import { Badge, Card, Empty, Loadable, PageHeader, Table, Tabs } from '../../components/ui'
import { FormModal, options } from '../../components/FormModal'
import { RunPanel } from './RunPanel'
import { ListPlus, Play } from 'lucide-react'

const inputTypes = options('BONUS', 'ARREARS', 'ONE_TIME_EARNING', 'REIMBURSEMENT', 'ONE_TIME_DEDUCTION', 'OVERTIME_HOURS')

function ReadinessList({ value }: { value: Readiness }) {
  const items: [string, number][] = [
    ['without a salary', value.missingSalary],
    ['without a verified bank account', value.unverifiedBank],
    ['leave requests undecided', value.pendingLeave],
    ['attendance corrections undecided', value.pendingCorrections],
    ['extra payments undecided', value.pendingInputs],
  ]
  const open = items.filter(([, n]) => n > 0)
  return (
    <div>
      <p className="text-sm">{value.eligibleEmployees} people will be paid.</p>
      {open.length ? (
        <ul className="mt-4 grid gap-2 sm:grid-cols-2">
          {open.map(([text, n]) => <li key={text} className="flex items-baseline gap-3 rounded-sm bg-raised px-4 py-3 text-sm"><span className="num font-display text-xl text-warn">{n}</span>{text}</li>)}
        </ul>
      ) : <p className="mt-2 text-sm text-good">Nothing is holding this month up.</p>}
    </div>
  )
}

function Inputs({ period }: { period: Period }) {
  const { has, me } = useAuth()
  const { act, busy } = useAct()
  const manage = has('payroll_input:manage') && period.status === 'OPEN'
  const self = me?.activeCompany?.employeeId
  const currency = me?.activeCompany?.currency
  const inputs = useGet<PayrollInput[]>(`/payroll-periods/${period.id}/inputs`)
  const people = useEmployeeOptions(manage).filter((p) => p.value !== self)
  const [editing, setEditing] = useState<PayrollInput | 'new' | null>(null)
  const [rejecting, setRejecting] = useState<PayrollInput | null>(null)
  return (
    <Card title="Extra payments and deductions" action={manage && <button className="btn btn-primary" onClick={() => setEditing('new')}>Add</button>}>
      <p className="mb-4 text-sm text-muted">{period.status === 'OPEN' ? 'Someone other than the person who entered it has to approve each one.' : 'This month is locked, so these can no longer change.'}</p>
      <Loadable q={inputs}>
        <Table
          rows={inputs.data ?? []}
          rowKey={(i) => i.id}
          empty={<Empty icon={ListPlus} compact title="Nothing extra this month">Bonuses, reimbursements and one-off deductions for this month go here.</Empty>}
          columns={[
            { key: 'who', header: 'Person', cell: (i) => <>{i.employeeName}<span className="block text-xs text-muted">{i.employeeCode}</span></> },
            { key: 'what', header: 'For', cell: (i) => <>{i.label}<span className="block text-xs text-muted">{label(i.inputType)}{i.notes && `, ${i.notes}`}</span></> },
            { key: 'amount', header: 'Amount', align: 'right', cell: (i) => i.inputType === 'OVERTIME_HOURS' ? `${number(i.amount, 2)} hours` : money(i.amount, currency) },
            { key: 'status', header: 'Status', cell: (i) => <Badge status={i.status} /> },
            {
              key: 'act',
              header: '',
              align: 'right',
              cell: (i) => {
                const cancel = <button className="btn btn-danger" disabled={busy} onClick={() => act(() => post(`/payroll-inputs/${i.id}/cancel`, { version: i.version }), 'Cancelled')}>Cancel</button>
                if (manage && i.status === 'APPROVED') return cancel
                if (!manage || i.status !== 'PENDING') return null
                const mine = i.createdBy === me?.userId || i.updatedBy === me?.userId || i.employeeId === self
                return (
                  <div className="flex justify-end gap-2">
                    {i.employeeId !== self && <button className="btn btn-ghost" onClick={() => setEditing(i)}>Edit</button>}
                    {mine ? cancel : (
                      <>
                        <button className="btn btn-ghost" onClick={() => setRejecting(i)}>Reject</button>
                        <button className="btn btn-primary" disabled={busy} onClick={() => act(() => post(`/payroll-inputs/${i.id}/approve`, { version: i.version }), 'Approved')}>Approve</button>
                      </>
                    )}
                  </div>
                )
              },
            },
          ]}
        />
      </Loadable>
      {editing && (
        <FormModal
          title={editing === 'new' ? 'Add a payment or deduction' : 'Edit'}
          fields={[
            { name: 'employeeId', label: 'Person', type: 'select', required: true, options: people, wide: true },
            { name: 'inputType', label: 'Type', type: 'select', required: true, options: inputTypes },
            { name: 'amount', label: 'Amount or hours', type: 'decimal', required: true },
            { name: 'label', label: 'Shown on the payslip as', required: true, wide: true, maxLength: 80 },
            { name: 'notes', label: 'Notes', type: 'textarea' },
          ]}
          initial={editing === 'new' ? undefined : editing}
          done="Saved and waiting for approval"
          onClose={() => setEditing(null)}
          onSubmit={(p) => editing === 'new' ? post(`/payroll-periods/${period.id}/inputs`, p) : put(`/payroll-inputs/${editing.id}`, { ...p, version: editing.version })}
        />
      )}
      {rejecting && <FormModal title="Reject this?" fields={[{ name: 'notes', label: 'Why', type: 'textarea', required: true }]} submitLabel="Reject" danger done="Rejected" onClose={() => setRejecting(null)} onSubmit={(p) => post(`/payroll-inputs/${rejecting.id}/reject`, { ...p, version: rejecting.version })} />}
    </Card>
  )
}

export function PeriodPage() {
  const { id = '' } = useParams()
  const navigate = useNavigate()
  const { has } = useAuth()
  const { act, busy } = useAct()
  const period = useGet<Period>('/payroll-periods/' + id)
  const p = period.data
  const readiness = useGet<Readiness>(p && p.status !== 'FINALIZED' && `/payroll-periods/${id}/readiness`)
  const runs = useGet<Run[]>('/payroll-runs?periodId=' + id)
  const [tab, setTab] = useState<'run' | 'inputs' | 'past'>('run')
  const [editing, setEditing] = useState(false)
  const manage = has('payroll_period:manage')
  const run = runs.data?.find((r) => r.status !== 'VOID')
  const voided = runs.data?.filter((r) => r.status === 'VOID') ?? []
  const canUnlock = p?.status === 'LOCKED' && run?.status !== 'SUBMITTED' && run?.status !== 'APPROVED'
  return (
    <>
      <Link to="/app/payroll" className="mb-4 inline-block text-sm text-muted hover:text-ink">Back to payroll</Link>
      <Loadable q={period}>
        {p && (
          <>
            <PageHeader
              title={p.name}
              subtitle={<span className="flex flex-wrap items-center gap-3"><Badge status={p.status} />Attendance up to {date(p.cutoffDate)}. Pay date {date(p.paymentDate)}.</span>}
              actions={
                manage && p.status !== 'FINALIZED' && (
                  <>
                    {p.status === 'OPEN' && !runs.data?.length && <button className="btn btn-danger" disabled={busy} onClick={() => act(async () => { await del(`/payroll-periods/${p.id}?version=${p.version}`); navigate('/app/payroll') }, 'Month removed')}>Remove</button>}
                    {p.status === 'OPEN' && <button className="btn btn-ghost" onClick={() => setEditing(true)}>Change dates</button>}
                    {p.status === 'OPEN' && <button className="btn btn-ghost" disabled={busy} onClick={() => act(() => post(`/payroll-periods/${p.id}/lock`, { version: p.version }), 'Month locked')}>Lock</button>}
                    {canUnlock && <button className="btn btn-ghost" disabled={busy} onClick={() => act(() => post(`/payroll-periods/${p.id}/unlock`, { version: p.version }), 'Month unlocked. Recalculate after your changes.')}>Unlock</button>}
                  </>
                )
              }
            />
            {p.status !== 'FINALIZED' && <Card title="Before you run payroll" className="mb-8"><Loadable q={readiness}>{readiness.data && <ReadinessList value={readiness.data} />}</Loadable></Card>}
            <Tabs tabs={[{ id: 'run', label: 'Payroll run' }, { id: 'inputs', label: 'Extras', count: readiness.data?.pendingInputs }, ...(voided.length ? [{ id: 'past' as const, label: 'Voided runs' }] : [])]} value={tab} onChange={setTab} />
            {tab === 'run' && (
              <Loadable q={runs}>
                {run ? <RunPanel key={run.id} run={run} /> : (
                  <Empty icon={Play} title="No run for this month yet">
                    {has('payroll_run:create') ? <><p>Starting a run does not pay anyone. You calculate and review it first.</p><button className="btn btn-primary mt-4" disabled={busy} onClick={() => act(() => post(`/payroll-periods/${p.id}/runs`), 'Run started')}>Start the run</button></> : 'A payroll admin starts it.'}
                  </Empty>
                )}
              </Loadable>
            )}
            {tab === 'inputs' && <Inputs period={p} />}
            {tab === 'past' && <Card><Table rows={voided} rowKey={(r) => r.id} columns={[{ key: 'n', header: 'Run', cell: (r) => r.runNumber }, { key: 'net', header: 'Net pay', align: 'right', cell: (r) => money(r.totalNet, r.currency) }, { key: 'why', header: 'Reason', cell: (r) => r.voidReason ?? '—' }]} /></Card>}
            {editing && <FormModal title="Change dates" fields={[{ name: 'cutoffDate', label: 'Attendance up to', type: 'date', required: true, min: p.periodStart, max: p.periodEnd }, { name: 'paymentDate', label: 'Pay date', type: 'date', required: true }]} initial={p} done="Dates changed" onClose={() => setEditing(false)} onSubmit={(v) => put('/payroll-periods/' + p.id, { ...v, version: p.version })} />}
          </>
        )}
      </Loadable>
    </>
  )
}
