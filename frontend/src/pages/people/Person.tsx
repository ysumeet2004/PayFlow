import { useState } from 'react'
import { Link, useParams } from 'react-router'
import { del, post } from '../../lib/api'
import { useAct, useDownload } from '../../lib/act'
import { useAuth } from '../../lib/auth'
import { useGet } from '../../lib/hooks'
import { bankFields } from '../../lib/fields'
import { date, dateTime, label, money, thisMonth, today } from '../../lib/format'
import type { AttendanceMonth, BankAccount, Employee, LeaveBalance, Payslip, SalaryAssignment, SalaryStructure, StatusEvent } from '../../lib/types'
import { Badge, Card, Empty, Facts, Loadable, PageHeader, Table, Tabs } from '../../components/ui'
import { FormModal, options } from '../../components/FormModal'
import { BreakdownTable } from '../../components/Breakdown'
import { Balances } from '../../components/Leave'
import { MonthCalendar, MonthPicker } from '../../components/MonthCalendar'
import { EmployeeForm, jobValues, useJobFields } from './EmployeeForm'
import { Wallet, Landmark, Receipt } from 'lucide-react'

type Tab = 'details' | 'salary' | 'bank' | 'leave' | 'attendance' | 'payslips' | 'history'

const transitions: Record<string, string[]> = {
  ACTIVE: ['ON_LEAVE', 'NOTICE_PERIOD', 'TERMINATED'],
  ON_LEAVE: ['ACTIVE'],
  NOTICE_PERIOD: ['ACTIVE', 'TERMINATED'],
}

function Details({ e }: { e: Employee }) {
  return (
    <div className="grid gap-4 lg:grid-cols-2">
      <Card title="Job">
        <Facts items={[['Employment', label(e.employmentType)], ['Joined', date(e.hireDate)], ['Department', e.department?.name], ['Designation', e.designation?.name], ['Location', e.location?.name], ['Reports to', e.reportingManager?.name], ['Direct reports', e.directReports], ['In payroll', e.payrollEligible ? 'Yes' : 'No'], ...(e.terminationDate ? [['Last day', date(e.terminationDate)] as [string, string], ['Leaving reason', e.terminationReason] as [string, string | undefined]] : [])]} />
      </Card>
      <Card title="Personal">
        <Facts items={[['Work email', e.email], ['Phone', e.phone], ['Date of birth', date(e.dateOfBirth)], ['Tax ID', e.taxIdMasked], ['Address', [e.addressLine1, e.addressLine2, e.city, e.state, e.postalCode, e.countryCode].filter(Boolean).join(', ')], ['Emergency contact', [e.emergencyContactName, e.emergencyContactRelationship, e.emergencyContactPhone].filter(Boolean).join(', ')], ['PayFlow sign-in', e.hasLogin ? 'Yes' : 'Not invited']]} />
      </Card>
    </div>
  )
}

function Salary({ e, own }: { e: Employee; own: boolean }) {
  const { has } = useAuth()
  const { act, busy } = useAct()
  const history = useGet<SalaryAssignment[]>(`/employees/${e.id}/salary`)
  const [open, setOpen] = useState(false)
  const structures = useGet<SalaryStructure[]>(open && '/salary-structures')
  const rows = [...(history.data ?? [])].sort((a, b) => b.effectiveFrom.localeCompare(a.effectiveFrom))
  const editable = has('salary:manage') && !own && e.employmentStatus !== 'TERMINATED' && e.employmentStatus !== 'PENDING_REVIEW'
  const versions = (structures.data ?? []).flatMap((s) => s.versions.filter((v) => v.status !== 'DRAFT').map((v) => ({ value: v.id, label: `${s.name}, version ${v.versionNo} from ${date(v.effectiveFrom)}` })))
  return (
    <Loadable q={history}>
      <div className="grid items-start gap-4 lg:grid-cols-2">
        <Card title="Salary history" action={editable && <button className="btn btn-primary" onClick={() => setOpen(true)}>{rows.length ? 'Revise salary' : 'Set salary'}</button>}>
          <Table
            rows={rows}
            rowKey={(a) => a.id}
            empty={<Empty icon={Wallet} compact title="No salary set">This person cannot be paid until one is.</Empty>}
            columns={[
              { key: 'from', header: 'From', cell: (a) => <>{date(a.effectiveFrom)}<span className="block text-xs text-muted">{label(a.reason)}{a.effectiveTo && `, until ${date(a.effectiveTo)}`}</span></> },
              { key: 'structure', header: 'Structure', cell: (a) => `${a.structureName} v${a.structureVersionNo}` },
              { key: 'ctc', header: 'Annual cost', align: 'right', cell: (a) => money(a.annualCtc, a.currency) },
              { key: 'act', header: '', align: 'right', cell: (a) => editable && a.id === rows[0].id && <button className="btn btn-danger" disabled={busy} onClick={() => act(() => del(`/employees/${e.id}/salary/${a.id}?version=${a.version}`), 'Salary change removed')}>Undo</button> },
            ]}
          />
        </Card>
        {rows[0]?.breakdown && <Card title="Monthly breakdown"><BreakdownTable value={rows[0].breakdown} currency={rows[0].currency} /></Card>}
      </div>
      {open && (
        <FormModal
          title={rows.length ? 'Revise salary' : 'Set salary'}
          fields={[
            { name: 'annualCtc', label: 'Annual cost to company', type: 'decimal', required: true },
            { name: 'effectiveFrom', label: 'Starts on', type: 'date', required: true, min: e.hireDate },
            { name: 'reason', label: 'Reason', type: 'select', required: true, options: rows.length ? options('REVISION', 'PROMOTION', 'CORRECTION') : options('JOINING') },
            { name: 'structureVersionId', label: 'Salary structure', type: 'select', options: versions, placeholder: 'Company default', wide: true },
            { name: 'notes', label: 'Notes', type: 'textarea' },
          ]}
          initial={{ reason: rows.length ? 'REVISION' : 'JOINING', effectiveFrom: rows.length ? thisMonth() + '-01' : e.hireDate }}
          done="Salary saved"
          onClose={() => setOpen(false)}
          onSubmit={(p) => post(`/employees/${e.id}/salary`, p)}
        />
      )}
    </Loadable>
  )
}

function Bank({ e, own }: { e: Employee; own: boolean }) {
  const { has } = useAuth()
  const { act, busy } = useAct()
  const accounts = useGet<BankAccount[]>(`/employees/${e.id}/bank-accounts`)
  const [dialog, setDialog] = useState<'add' | BankAccount | null>(null)
  const manage = has('employee:bank:manage') && !own
  return (
    <Card title="Bank accounts" action={manage && <button className="btn btn-ghost" onClick={() => setDialog('add')}>Add account</button>}>
      <Loadable q={accounts}>
        <Table
          rows={accounts.data ?? []}
          rowKey={(b) => b.id}
          empty={<Empty icon={Landmark} compact title="No bank account">Salary transfers need a verified account.</Empty>}
          columns={[
            { key: 'bank', header: 'Bank', cell: (b) => <>{b.bankName}<span className="block text-xs text-muted">{b.bankCode}</span></> },
            { key: 'holder', header: 'Holder', cell: (b) => b.accountHolderName },
            { key: 'no', header: 'Account', cell: (b) => <span className="num">{b.accountNumberMasked}</span> },
            { key: 'status', header: 'Status', cell: (b) => <><Badge status={b.status} />{b.rejectionReason && <span className="mt-1 block text-xs text-muted">{b.rejectionReason}</span>}</> },
            {
              key: 'act',
              header: '',
              align: 'right',
              cell: (b) => manage && b.status === 'PENDING_VERIFICATION' && (
                <div className="flex justify-end gap-2">
                  <button className="btn btn-ghost" onClick={() => setDialog(b)}>Reject</button>
                  <button className="btn btn-primary" disabled={busy} onClick={() => act(() => post(`/employees/${e.id}/bank-accounts/${b.id}/verify`), 'Account verified')}>Verify</button>
                </div>
              ),
            },
          ]}
        />
      </Loadable>
      {dialog === 'add' && <FormModal title="Add a bank account" fields={bankFields} done="Account added" onClose={() => setDialog(null)} onSubmit={(p) => post(`/employees/${e.id}/bank-accounts`, p)} />}
      {dialog && dialog !== 'add' && <FormModal title="Reject this account?" fields={[{ name: 'reason', label: 'Reason', type: 'textarea', required: true, maxLength: 300 }]} submitLabel="Reject" danger done="Account rejected" onClose={() => setDialog(null)} onSubmit={(p) => post(`/employees/${e.id}/bank-accounts/${dialog.id}/reject`, p)} />}
    </Card>
  )
}

function LeaveTab({ e, own }: { e: Employee; own: boolean }) {
  const { has } = useAuth()
  const year = Number(today().slice(0, 4))
  const balances = useGet<LeaveBalance[]>(`/employees/${e.id}/leave-balances?year=${year}`)
  const [open, setOpen] = useState(false)
  return (
    <Loadable q={balances}>
      {has('leave:admin') && !own && <div className="mb-4 flex justify-end"><button className="btn btn-ghost" onClick={() => setOpen(true)}>Adjust balance</button></div>}
      <Balances rows={balances.data ?? []} />
      {open && (
        <FormModal
          title="Adjust leave balance"
          fields={[
            { name: 'leaveTypeId', label: 'Leave type', type: 'select', required: true, options: (balances.data ?? []).map((b) => ({ value: b.leaveTypeId, label: b.name })) },
            { name: 'year', label: 'Year', type: 'int', required: true, min: year - 1, max: year },
            { name: 'days', label: 'Days', type: 'decimal', required: true, hint: 'Use a minus sign to take days away' },
            { name: 'reason', label: 'Reason', type: 'textarea', required: true, maxLength: 300 },
          ]}
          initial={{ year }}
          done="Balance adjusted"
          onClose={() => setOpen(false)}
          onSubmit={(p) => post(`/employees/${e.id}/leave-adjustments`, p)}
        />
      )}
    </Loadable>
  )
}

function AttendanceTab({ e }: { e: Employee }) {
  const [month, setMonth] = useState(thisMonth())
  const view = useGet<AttendanceMonth>(`/attendance/employees/${e.id}/month?month=${month}`)
  return <><div className="mb-4"><MonthPicker value={month} onChange={setMonth} /></div><Loadable q={view}>{view.data && <MonthCalendar month={view.data} />}</Loadable></>
}

function Payslips({ e }: { e: Employee }) {
  const payslips = useGet<Payslip[]>(`/employees/${e.id}/payslips`)
  const { busy, download } = useDownload()
  return (
    <Card>
      <Loadable q={payslips}>
        <Table
          rows={payslips.data ?? []}
          rowKey={(p) => p.id}
          empty={<Empty icon={Receipt} compact title="No payslips yet">They appear here once a payroll that includes this person is published.</Empty>}
          columns={[
            { key: 'month', header: 'Month', cell: (p) => `${p.periodName}${p.versionNo > 1 ? `, version ${p.versionNo}` : ''}` },
            { key: 'net', header: 'Net pay', align: 'right', cell: (p) => money(p.netPay, p.currency) },
            { key: 'status', header: 'Status', cell: (p) => <Badge status={p.status} /> },
            { key: 'get', header: '', align: 'right', cell: (p) => <button className="btn btn-ghost" disabled={busy} onClick={() => download(`/payslips/${p.id}/download`)}>Download PDF</button> },
          ]}
        />
      </Loadable>
    </Card>
  )
}

function History({ e }: { e: Employee }) {
  const events = useGet<StatusEvent[]>(`/employees/${e.id}/status-history`)
  return (
    <Card>
      <Loadable q={events}>
        <Table
          rows={events.data ?? []}
          rowKey={(h) => h.changedAt + h.toStatus}
          columns={[
            { key: 'to', header: 'Status', cell: (h) => <Badge status={h.toStatus} /> },
            { key: 'from', header: 'Effective', cell: (h) => date(h.effectiveDate) },
            { key: 'why', header: 'Reason', cell: (h) => h.reason ?? '—' },
            { key: 'by', header: 'Changed by', cell: (h) => <>{h.changedBy ?? '—'}<span className="block text-xs text-muted">{dateTime(h.changedAt)}</span></> },
          ]}
        />
      </Loadable>
    </Card>
  )
}

function StatusDialog({ e, onClose }: { e: Employee; onClose: () => void }) {
  return (
    <FormModal
      title="Change status"
      intro="Leaving is permanent. The record stays, but it can no longer be edited."
      fields={[
        { name: 'toStatus', label: 'New status', type: 'select', required: true, options: options(...(transitions[e.employmentStatus] ?? [])) },
        { name: 'effectiveDate', label: 'From', type: 'date', required: true },
        { name: 'reason', label: 'Reason', type: 'textarea', hint: 'Required when someone leaves' },
      ]}
      initial={{ effectiveDate: today() }}
      submitLabel="Change status"
      done="Status changed"
      onClose={onClose}
      onSubmit={(p) => post(`/employees/${e.id}/status`, { ...p, version: e.version })}
    />
  )
}

function ApproveDialog({ e, onClose }: { e: Employee; onClose: () => void }) {
  return <FormModal title={`Approve ${e.fullName}`} fields={useJobFields(e.id)} initial={{ ...jobValues(e), employmentType: e.employmentType ?? 'FULL_TIME', hireDate: e.hireDate ?? today() }} submitLabel="Approve" done="Approved and active" onClose={onClose} onSubmit={(p) => post(`/employees/${e.id}/onboarding/approve`, { ...p, version: e.version })} />
}

export function Person() {
  const { id = '' } = useParams()
  const { me, has, hasAny } = useAuth()
  const person = useGet<Employee>('/employees/' + id)
  const [chosen, setTab] = useState<Tab | null>(null)
  const [dialog, setDialog] = useState<'edit' | 'status' | 'approve' | 'return' | null>(null)
  const e = person.data
  const own = me?.activeCompany?.employeeId === id
  const manage = has('employee:manage')
  const full = hasAny('employee:read', 'employee:manage')
  const tabs: { id: Tab; label: string }[] = [
    ...(full ? [{ id: 'details' as const, label: 'Details' }] : []),
    ...(hasAny('salary:read', 'salary:manage') ? [{ id: 'salary' as const, label: 'Salary' }] : []),
    ...(hasAny('employee:bank:read', 'employee:bank:manage') ? [{ id: 'bank' as const, label: 'Bank' }] : []),
    ...(has('leave:read') ? [{ id: 'leave' as const, label: 'Leave' }] : []),
    ...(has('attendance:read') ? [{ id: 'attendance' as const, label: 'Attendance' }] : []),
    ...(has('payslip:read') ? [{ id: 'payslips' as const, label: 'Payslips' }] : []),
    ...(full ? [{ id: 'history' as const, label: 'History' }] : []),
  ]
  const tab = chosen ?? tabs[0]?.id
  return (
    <>
      <Link to="/app/employees" className="mb-4 inline-block text-sm text-muted hover:text-ink">Back to people</Link>
      <Loadable q={person}>
        {e && (
          <>
            <PageHeader
              title={e.fullName}
              subtitle={<span className="flex flex-wrap items-center gap-3"><Badge status={e.employmentStatus} />{[e.employeeCode, e.designation?.name, e.department?.name].filter(Boolean).join(' · ')}</span>}
              actions={
                manage && (
                  <>
                    {e.employmentStatus === 'PENDING_REVIEW' && !own && <><button className="btn btn-ghost" onClick={() => setDialog('return')}>Ask for changes</button><button className="btn btn-primary" onClick={() => setDialog('approve')}>Approve</button></>}
                    {transitions[e.employmentStatus] && <><button className="btn btn-ghost" onClick={() => setDialog('status')}>Change status</button><button className="btn btn-primary" onClick={() => setDialog('edit')}>Edit</button></>}
                  </>
                )
              }
            />
            <Tabs tabs={tabs} value={tab} onChange={setTab} />
            {tab === 'details' && <Details e={e} />}
            {tab === 'salary' && <Salary e={e} own={own} />}
            {tab === 'bank' && <Bank e={e} own={own} />}
            {tab === 'leave' && <LeaveTab e={e} own={own} />}
            {tab === 'attendance' && <AttendanceTab e={e} />}
            {tab === 'payslips' && <Payslips e={e} />}
            {tab === 'history' && <History e={e} />}
            {dialog === 'edit' && <EmployeeForm employee={e} onClose={() => setDialog(null)} />}
            {dialog === 'status' && <StatusDialog e={e} onClose={() => setDialog(null)} />}
            {dialog === 'approve' && <ApproveDialog e={e} onClose={() => setDialog(null)} />}
            {dialog === 'return' && <FormModal title="Ask for changes" intro="They see this note and can send their details again." fields={[{ name: 'reason', label: 'What needs changing', type: 'textarea', required: true }]} submitLabel="Send back" done="Sent back for changes" onClose={() => setDialog(null)} onSubmit={(p) => post(`/employees/${e.id}/onboarding/return`, { ...p, version: e.version })} />}
          </>
        )}
      </Loadable>
    </>
  )
}
