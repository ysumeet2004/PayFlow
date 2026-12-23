import { useState } from 'react'
import { Link } from 'react-router'
import clsx from 'clsx'
import { post } from '../../lib/api'
import { useAct, useDownload } from '../../lib/act'
import { useAuth } from '../../lib/auth'
import { useGet } from '../../lib/hooks'
import { dateTime, label, money, number } from '../../lib/format'
import type { DepartmentTotal, Payslip, Run, RunEvent, RunException, RunResult, RunResultDetail } from '../../lib/types'
import { Badge, Card, Empty, Loadable, Modal, Stat, Table, Tabs } from '../../components/ui'
import { FormModal } from '../../components/FormModal'
import { LineGroup } from '../../components/Breakdown'
import { Calculator, UsersRound } from 'lucide-react'

const steps = [
  { label: 'Calculate', after: ['CALCULATED', 'SUBMITTED', 'APPROVED', 'FINALIZED'] },
  { label: 'Send for approval', after: ['SUBMITTED', 'APPROVED', 'FINALIZED'] },
  { label: 'Finance approves', after: ['APPROVED', 'FINALIZED'] },
  { label: 'Finalize', after: ['FINALIZED'] },
]

type Dialog = 'reject' | 'void' | 'approve' | 'finalize' | RunException | null

function Steps({ status }: { status: string }) {
  const current = steps.findIndex((s) => !s.after.includes(status))
  return (
    <ol className="grid gap-2 sm:grid-cols-4">
      {steps.map((s, i) => {
        const done = s.after.includes(status)
        return (
          <li key={s.label} aria-current={i === current ? 'step' : undefined} className={clsx('border-t-2 pt-3 text-sm', done ? 'border-good text-ink' : i === current ? 'border-accent text-ink' : 'border-line text-muted')}>
            {s.label}<span className="block text-xs text-muted">{done ? 'Done' : i === current ? 'Next' : 'Later'}</span>
          </li>
        )
      })}
    </ol>
  )
}

function ResultDialog({ run, result, onClose }: { run: Run; result: RunResult; onClose: () => void }) {
  const detail = useGet<RunResultDetail>(`/payroll-runs/${run.id}/results/${result.employeeId}`)
  const of = (kind: string) => (detail.data?.lines ?? []).filter((l) => l.lineType === kind).map((l) => ({ name: l.componentName, amount: l.amount, note: l.formula }))
  return (
    <Modal title={result.employeeName} open onClose={onClose}>
      <p className="mb-5 text-sm text-muted">Paid for {number(result.payableDays, 1)} of {number(result.denominatorDays, 1)} days{Number(result.lopDays) > 0 && `, ${number(result.lopDays, 1)} unpaid`}.</p>
      <Loadable q={detail}>
        <div className="space-y-5">
          {detail.data?.exceptions?.map((x) => <p key={x.id} className={clsx('text-sm', x.severity === 'BLOCKING' ? 'text-bad' : 'text-warn')}>{x.message}</p>)}
          <LineGroup title="Earnings" lines={of('EARNING')} currency={run.currency} />
          <LineGroup title="Deductions" lines={of('DEDUCTION')} currency={run.currency} />
          <LineGroup title="Paid by the company" lines={of('EMPLOYER_CONTRIBUTION')} currency={run.currency} />
          {Number(result.roundingAdjustment) !== 0 && <LineGroup title="Rounding" lines={[{ name: 'Rounding adjustment', amount: result.roundingAdjustment }]} currency={run.currency} />}
          <div className="flex items-end justify-between rounded-sm bg-raised px-4 py-3"><span className="text-sm text-muted">Net pay</span><span className="num font-display text-2xl text-accent">{money(result.netPay, run.currency)}</span></div>
        </div>
      </Loadable>
    </Modal>
  )
}

function Payslips({ run }: { run: Run }) {
  const { has } = useAuth()
  const { act, busy } = useAct()
  const { busy: downloading, download } = useDownload()
  const payslips = useGet<Payslip[]>(`/payroll-runs/${run.id}/payslips`)
  const unpublished = payslips.data?.filter((p) => p.status === 'GENERATED').length ?? 0
  return (
    <Card title="Payslips" action={has('payslip:publish') && unpublished > 0 && <button className="btn btn-primary" disabled={busy} onClick={() => act(() => post(`/payroll-runs/${run.id}/payslips/publish`), 'Payslips published')}>Publish {unpublished}</button>}>
      <Loadable q={payslips}>
        <Table
          rows={payslips.data ?? []}
          rowKey={(p) => p.id}
          columns={[
            { key: 'who', header: 'Person', cell: (p) => <>{p.employeeName}<span className="block text-xs text-muted">{p.employeeCode}{p.versionNo > 1 && `, version ${p.versionNo}`}</span></> },
            { key: 'net', header: 'Net pay', align: 'right', cell: (p) => money(p.netPay, p.currency) },
            { key: 'status', header: 'Status', cell: (p) => <Badge status={p.status} /> },
            {
              key: 'act',
              header: '',
              align: 'right',
              cell: (p) => (
                <div className="flex justify-end gap-2">
                  {has('payslip:generate') && p.status !== 'SUPERSEDED' && <button className="btn btn-ghost" disabled={busy} onClick={() => act(() => post(`/payslips/${p.id}/regenerate`, { version: p.version }), 'New PDF made')}>Remake PDF</button>}
                  <button className="btn btn-ghost" disabled={downloading} onClick={() => download(`/payslips/${p.id}/download`)}>Download</button>
                </div>
              ),
            },
          ]}
        />
      </Loadable>
    </Card>
  )
}

export function RunPanel({ run }: { run: Run }) {
  const { has } = useAuth()
  const { act, busy } = useAct()
  const calculated = run.calculationVersion > 0
  const path = '/payroll-runs/' + run.id
  const results = useGet<RunResult[]>(calculated && path + '/results')
  const exceptions = useGet<RunException[]>(calculated && path + '/exceptions')
  const [tab, setTab] = useState<'people' | 'issues' | 'departments' | 'payslips' | 'history'>('people')
  const departments = useGet<DepartmentTotal[]>(calculated && tab === 'departments' && path + '/departments')
  const history = useGet<RunEvent[]>(tab === 'history' && path + '/history')
  const [person, setPerson] = useState<RunResult | null>(null)
  const [dialog, setDialog] = useState<Dialog>(null)
  const go = (action: string, done: string) => act(() => post(`${path}/${action}`, { version: run.version }), done)
  const recalculable = ['DRAFT', 'CALCULATED', 'REJECTED'].includes(run.status)
  const warnings = (exceptions.data ?? []).filter((x) => x.status === 'OPEN' && x.severity === 'WARNING')
  const open = run.blockingExceptionCount + run.openWarningCount
  const shown = [...(exceptions.data ?? [])].sort((a, b) => Number(b.status === 'OPEN') - Number(a.status === 'OPEN') || a.severity.localeCompare(b.severity))
  return (
    <div className="space-y-6">
      <Card>
        <Steps status={run.status} />
        <div className="mt-6 flex flex-wrap items-center justify-between gap-4">
          <div className="flex items-center gap-3 text-sm text-muted"><Badge status={run.status} />{run.calculatedAt && `Calculated ${dateTime(run.calculatedAt)}`}</div>
          <div className="flex flex-wrap gap-2">
            {has('payroll_run:create') && recalculable && <button className="btn btn-danger" onClick={() => setDialog('void')}>Void run</button>}
            {has('payroll_run:calculate') && recalculable && <button className={clsx('btn', run.status === 'CALCULATED' ? 'btn-ghost' : 'btn-primary')} disabled={busy} onClick={() => go('calculate', 'Payroll calculated')}>{busy ? 'Working' : calculated ? 'Recalculate' : 'Calculate'}</button>}
            {has('payroll_run:submit') && run.status === 'CALCULATED' && <button className="btn btn-primary" disabled={busy || open > 0} onClick={() => go('submit', 'Sent for approval')}>Send for approval</button>}
            {has('payroll_run:submit') && run.status === 'SUBMITTED' && <button className="btn btn-ghost" disabled={busy} onClick={() => go('withdraw', 'Withdrawn')}>Withdraw</button>}
            {has('payroll_run:approve') && run.status === 'SUBMITTED' && <><button className="btn btn-danger" onClick={() => setDialog('reject')}>Reject</button><button className="btn btn-primary" onClick={() => setDialog('approve')}>Approve</button></>}
            {has('payroll_run:finalize') && run.status === 'APPROVED' && <button className="btn btn-primary" onClick={() => setDialog('finalize')}>Finalize</button>}
            {has('payment:read') && run.status === 'FINALIZED' && <Link className="btn btn-primary" to="/app/payments">Go to payments</Link>}
          </div>
        </div>
        {run.status === 'CALCULATED' && open > 0 && has('payroll_run:submit') && <p className="mt-3 text-right text-xs text-warn">Deal with {open} open {open === 1 ? 'issue' : 'issues'} before sending this for approval.</p>}
      </Card>

      {calculated && (
        <div className="grid grid-cols-1 gap-4 sm:grid-cols-2 xl:grid-cols-4">
          <Stat label="Net pay" value={money(run.totalNet, run.currency)} hint={`${run.employeeCount} people`} />
          <Stat label="Gross" value={money(run.totalGross, run.currency)} />
          <Stat label="Deductions" value={money(run.totalDeductions, run.currency)} />
          <Stat label="Company contributions" value={money(run.totalEmployerContributions, run.currency)} />
        </div>
      )}

      <div>
        <Tabs
          tabs={[
            { id: 'people', label: 'People' },
            { id: 'issues', label: 'Issues', count: open },
            { id: 'departments', label: 'Departments' },
            ...(run.status === 'FINALIZED' && has('payslip:read') ? [{ id: 'payslips' as const, label: 'Payslips' }] : []),
            { id: 'history', label: 'History' },
          ]}
          value={tab}
          onChange={setTab}
        />
        {!calculated && tab !== 'history' && <Empty icon={Calculator} title="Not calculated yet">Calculating locks attendance and leave for this month.</Empty>}
        {calculated && tab === 'people' && (
          <Card>
            <Loadable q={results}>
              <Table
                rows={results.data ?? []}
                rowKey={(r) => r.id}
                onRow={setPerson}
                empty={<Empty icon={UsersRound} title="Nobody to pay this month">Only active people with a salary are included.</Empty>}
                columns={[
                  { key: 'who', header: 'Person', cell: (r) => <>{r.employeeName}<span className="block text-xs text-muted">{r.employeeCode}{r.department && `, ${r.department}`}</span></> },
                  { key: 'days', header: 'Paid days', align: 'right', cell: (r) => <>{number(r.payableDays, 1)}{Number(r.lopDays) > 0 && <span className="block text-xs text-warn">{number(r.lopDays, 1)} unpaid</span>}</> },
                  { key: 'gross', header: 'Gross', align: 'right', cell: (r) => money(r.grossPay, run.currency) },
                  { key: 'ded', header: 'Deductions', align: 'right', cell: (r) => money(r.totalDeductions, run.currency) },
                  { key: 'net', header: 'Net pay', align: 'right', cell: (r) => <span className="text-accent">{money(r.netPay, run.currency)}</span> },
                ]}
              />
            </Loadable>
          </Card>
        )}
        {calculated && tab === 'issues' && (
          <Card>
            <Loadable q={exceptions}>
              <Table
                rows={shown}
                rowKey={(x) => x.id}
                empty={<Empty tone="good" title="No issues found">Nothing needs fixing before this run goes for approval.</Empty>}
                columns={[
                  { key: 'sev', header: 'Severity', cell: (x) => <Badge status={x.severity}>{x.severity === 'BLOCKING' ? 'Must fix' : 'Check'}</Badge> },
                  { key: 'who', header: 'Person', cell: (x) => x.employeeName ?? 'Whole run' },
                  { key: 'what', header: 'Issue', cell: (x) => <>{x.message}{x.resolutionNote && <span className="block text-xs text-muted">Note: {x.resolutionNote}</span>}</> },
                  { key: 'act', header: '', align: 'right', cell: (x) => x.status !== 'OPEN' ? <span className="text-xs text-good">Dealt with</span> : x.severity === 'WARNING' && run.status === 'CALCULATED' && has('payroll_run:calculate') ? <button className="btn btn-ghost" onClick={() => setDialog(x)}>Accept</button> : null },
                ]}
              />
              {warnings.length > 0 && run.status === 'CALCULATED' && <p className="mt-4 text-xs text-muted">Accepting a warning records your name and note. Recalculating clears earlier notes.</p>}
            </Loadable>
          </Card>
        )}
        {calculated && tab === 'departments' && (
          <Card>
            <Loadable q={departments}>
              <Table
                rows={departments.data ?? []}
                rowKey={(d) => d.department}
                columns={[
                  { key: 'd', header: 'Department', cell: (d) => d.department },
                  { key: 'n', header: 'People', align: 'right', cell: (d) => d.headcount },
                  { key: 'g', header: 'Gross', align: 'right', cell: (d) => money(d.gross, run.currency) },
                  { key: 'x', header: 'Deductions', align: 'right', cell: (d) => money(d.deductions, run.currency) },
                  { key: 'net', header: 'Net pay', align: 'right', cell: (d) => money(d.net, run.currency) },
                ]}
              />
            </Loadable>
          </Card>
        )}
        {tab === 'payslips' && <Payslips run={run} />}
        {tab === 'history' && (
          <Card>
            <Loadable q={history}>
              <Table
                rows={history.data ?? []}
                rowKey={(h) => h.createdAt + h.action}
                columns={[
                  { key: 'when', header: 'When', cell: (h) => dateTime(h.createdAt) },
                  { key: 'what', header: 'Action', cell: (h) => <>{label(h.action)}{h.comment && <span className="block text-xs text-muted">{h.comment}</span>}</> },
                  { key: 'who', header: 'By', cell: (h) => h.actorName ?? '—' },
                  { key: 'to', header: 'Became', cell: (h) => <Badge status={h.toStatus} /> },
                ]}
              />
            </Loadable>
          </Card>
        )}
      </div>

      {person && <ResultDialog run={run} result={person} onClose={() => setPerson(null)} />}
      {dialog === 'void' && <FormModal title="Void this run?" intro="You can start a new run for the month afterwards." fields={[{ name: 'reason', label: 'Reason', type: 'textarea', required: true }]} submitLabel="Void run" danger done="Run voided" onClose={() => setDialog(null)} onSubmit={(p) => post(path + '/void', { ...p, version: run.version })} />}
      {dialog === 'reject' && <FormModal title="Reject this payroll?" intro="It goes back to the payroll team to fix." fields={[{ name: 'comment', label: 'What needs fixing', type: 'textarea', required: true }]} submitLabel="Reject" danger done="Sent back" onClose={() => setDialog(null)} onSubmit={(p) => post(path + '/reject', { ...p, version: run.version })} />}
      {dialog === 'approve' && <FormModal title="Approve this payroll?" intro={`${money(run.totalNet, run.currency)} net for ${run.employeeCount} people. No money moves until a payment batch is authorized.`} fields={[{ name: 'comment', label: 'Comment', type: 'textarea' }]} submitLabel="Approve" done="Payroll approved" onClose={() => setDialog(null)} onSubmit={(p) => post(path + '/approve', { ...p, version: run.version })} />}
      {dialog === 'finalize' && <FormModal title="Finalize this payroll?" intro="This cannot be undone. Payslips are made from these numbers, and corrections go into next month." fields={[]} submitLabel="Finalize" done="Payroll finalized" onClose={() => setDialog(null)} onSubmit={() => post(path + '/finalize', { version: run.version })} />}
      {dialog && typeof dialog === 'object' && <FormModal title="Accept this warning" intro={dialog.message} fields={[{ name: 'note', label: 'Why is this fine', type: 'textarea', required: true }]} submitLabel="Accept" done="Warning accepted" onClose={() => setDialog(null)} onSubmit={(p) => post(`/payroll-exceptions/${dialog.id}/acknowledge`, { ...p, version: dialog.version })} />}
    </div>
  )
}
