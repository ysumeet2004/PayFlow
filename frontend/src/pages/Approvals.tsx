import { useState } from 'react'
import { post } from '../lib/api'
import { useAct } from '../lib/act'
import { useAuth } from '../lib/auth'
import { useGet } from '../lib/hooks'
import { date, label, time } from '../lib/format'
import type { Correction, LeaveRequest } from '../lib/types'
import { Badge, Card, Empty, Loadable, PageHeader, Table, Tabs } from '../components/ui'
import { FormModal } from '../components/FormModal'
import { LeaveDates, LeaveName } from '../components/Leave'

type Target = { path: string; version: number; title: string }

function Actions({ target, onReject }: { target: Target; onReject: (t: Target) => void }) {
  const { act, busy } = useAct()
  return (
    <div className="flex justify-end gap-2">
      <button className="btn btn-ghost" onClick={() => onReject(target)} aria-label={`Reject ${target.title}`}>Reject</button>
      <button className="btn btn-primary" disabled={busy} aria-label={`Approve ${target.title}`} onClick={() => act(() => post(target.path + '/approve', { version: target.version }), 'Approved')}>Approve</button>
    </div>
  )
}

export function Approvals() {
  const { has, me } = useAuth()
  const canLeave = has('leave:decide')
  const canCorrect = has('attendance_correction:decide')
  const [tab, setTab] = useState<'leave' | 'corrections'>(canLeave ? 'leave' : 'corrections')
  const [rejecting, setRejecting] = useState<Target | null>(null)
  const leave = useGet<LeaveRequest[]>(canLeave && '/leave-requests/inbox?status=PENDING')
  const corrections = useGet<Correction[]>(canCorrect && '/attendance-corrections?status=PENDING')
  const self = me?.activeCompany?.employeeId
  const tabs = [
    ...(canLeave ? [{ id: 'leave' as const, label: 'Leave', count: leave.data?.length }] : []),
    ...(canCorrect ? [{ id: 'corrections' as const, label: 'Attendance corrections', count: corrections.data?.length }] : []),
  ]
  return (
    <>
      <PageHeader title="Approvals" subtitle="Requests waiting for your decision." />
      <Tabs tabs={tabs} value={tab} onChange={setTab} />
      {tab === 'leave' ? (
        <Loadable q={leave}>
          <Card>
            <Table
              rows={leave.data ?? []}
              rowKey={(r) => r.id}
              empty={<Empty tone="good" title="No leave waiting for you">New requests from your team land here.</Empty>}
              columns={[
                { key: 'who', header: 'Person', cell: (r) => r.employeeName },
                { key: 'type', header: 'Type', cell: (r) => <LeaveName name={r.leaveTypeName} color={r.color} /> },
                { key: 'dates', header: 'Dates', cell: (r) => <LeaveDates request={r} /> },
                { key: 'why', header: 'Reason', cell: (r) => r.reason },
                { key: 'act', header: '', align: 'right', cell: (r) => r.employeeId === self ? <Badge status="PENDING" /> : <Actions onReject={setRejecting} target={{ path: `/leave-requests/${r.id}`, version: r.version, title: `leave for ${r.employeeName}` }} /> },
              ]}
            />
          </Card>
        </Loadable>
      ) : (
        <Loadable q={corrections}>
          <Card>
            <Table
              rows={corrections.data ?? []}
              rowKey={(c) => c.id}
              empty={<Empty tone="good" title="No corrections waiting for you">Attendance fixes your team asks for land here.</Empty>}
              columns={[
                { key: 'who', header: 'Person', cell: (c) => c.employeeName },
                { key: 'date', header: 'Date', cell: (c) => date(c.workDate) },
                { key: 'ask', header: 'Requested', cell: (c) => <>{label(c.requestedStatus)}{c.requestedClockInAt && <span className="num block text-xs text-muted">{time(c.requestedClockInAt, c.timezone)} – {time(c.requestedClockOutAt, c.timezone)}</span>}</> },
                { key: 'why', header: 'Reason', cell: (c) => c.reason },
                { key: 'act', header: '', align: 'right', cell: (c) => c.employeeId === self ? <Badge status="PENDING" /> : <Actions onReject={setRejecting} target={{ path: `/attendance-corrections/${c.id}`, version: c.version, title: `correction for ${c.employeeName}` }} /> },
              ]}
            />
          </Card>
        </Loadable>
      )}
      {rejecting && <FormModal title="Reject this request?" intro="The person sees your comment." fields={[{ name: 'comment', label: 'Comment', type: 'textarea', required: true }]} submitLabel="Reject" danger done="Rejected" onClose={() => setRejecting(null)} onSubmit={(p) => post(rejecting.path + '/reject', { ...p, version: rejecting.version })} />}
    </>
  )
}
