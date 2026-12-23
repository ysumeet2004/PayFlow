import { useState } from 'react'
import { post } from '../../lib/api'
import { useAct } from '../../lib/act'
import { useGet } from '../../lib/hooks'
import { date, label, thisMonth, time, toClock, shift, today, decisionNote } from '../../lib/format'
import type { AttendanceDay, AttendanceMonth, Correction } from '../../lib/types'
import { Badge, Card, Empty, Loadable, PageHeader, Table } from '../../components/ui'
import { FormModal, options, type FieldDef } from '../../components/FormModal'
import { MonthCalendar, MonthPicker } from '../../components/MonthCalendar'
import { ClipboardCheck } from 'lucide-react'

const fields: FieldDef[] = [
  { name: 'workDate', label: 'Date', type: 'date', required: true },
  { name: 'requestedStatus', label: 'It should say', type: 'select', options: options('PRESENT', 'HALF_DAY', 'ABSENT'), required: true },
  { name: 'in', label: 'Checked in', type: 'time', show: (v) => v.requestedStatus !== 'ABSENT' },
  { name: 'out', label: 'Checked out', type: 'time', hint: 'Earlier than check-in means the next day', show: (v) => v.requestedStatus !== 'ABSENT' },
  { name: 'reason', label: 'Reason', type: 'textarea', required: true, hint: 'At least 5 characters. Your approver reads this.' },
]

export function MyAttendance() {
  const [month, setMonth] = useState(thisMonth())
  const [day, setDay] = useState<Pick<AttendanceDay, 'date' | 'record'> | null>(null)
  const view = useGet<AttendanceMonth>('/me/attendance?month=' + month)
  const corrections = useGet<Correction[]>('/me/attendance/corrections')
  const { act, busy } = useAct()
  const current = view.data?.days.find((d) => d.date === today())?.record
  const live = month === thisMonth() && !!view.data

  return (
    <>
      <PageHeader
        title="My attendance"
        subtitle="Pick a past day to ask for a correction."
        actions={
          <>
            {live && !current && <button className="btn btn-primary" disabled={busy} onClick={() => act(() => post('/me/attendance/check-in'), 'Checked in')}>Check in</button>}
            {live && current?.clockInAt && !current.clockOutAt && <button className="btn btn-primary" disabled={busy} onClick={() => act(() => post('/me/attendance/check-out'), 'Checked out')}>Check out</button>}
            <button className="btn btn-ghost" onClick={() => setDay({ date: today(), record: current })}>Request correction</button>
          </>
        }
      />
      <div className="mb-4"><MonthPicker value={month} onChange={setMonth} /></div>
      <Loadable q={view}>{view.data && <MonthCalendar month={view.data} onDay={setDay} />}</Loadable>
      <Card title="Correction requests" className="mt-8">
        <Loadable q={corrections}>
          <Table
            rows={corrections.data ?? []}
            rowKey={(c) => c.id}
            empty={<Empty icon={ClipboardCheck} title="No corrections requested">If a day looks wrong, ask for a correction and your manager reviews it.</Empty>}
            columns={[
              { key: 'date', header: 'Date', cell: (c) => date(c.workDate) },
              { key: 'ask', header: 'Requested', cell: (c) => <>{label(c.requestedStatus)}{c.requestedClockInAt && <span className="num text-muted"> {time(c.requestedClockInAt, c.timezone)} – {time(c.requestedClockOutAt, c.timezone)}</span>}</> },
              { key: 'why', header: 'Reason', cell: (c) => <>{c.reason}{c.decisionComment && <span className="block text-xs text-muted">{decisionNote(c.approverName, c.decisionComment)}</span>}</> },
              { key: 'status', header: 'Status', cell: (c) => <Badge status={c.status} /> },
              { key: 'act', header: '', align: 'right', cell: (c) => c.status === 'PENDING' && <button className="btn btn-ghost" disabled={busy} onClick={() => act(() => post(`/me/attendance/corrections/${c.id}/cancel`, { version: c.version }), 'Request cancelled')}>Cancel</button> },
            ]}
          />
        </Loadable>
      </Card>
      {day && (
        <FormModal
          title="Request a correction"
          fields={fields}
          initial={{ workDate: day.date, requestedStatus: 'PRESENT', in: toClock(day.record?.clockInAt, view.data?.timezone), out: toClock(day.record?.clockOutAt, view.data?.timezone) }}
          submitLabel="Send request"
          done="Correction sent for approval"
          onClose={() => setDay(null)}
          onSubmit={(p) => post('/me/attendance/corrections', { workDate: p.workDate, requestedStatus: p.requestedStatus, reason: p.reason, ...shift(p.workDate as string, p.in, p.out, view.data?.timezone) })}
        />
      )}
    </>
  )
}
