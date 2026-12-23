import { useState } from 'react'
import { useGet, usePage } from '../lib/hooks'
import { addDays, label, thisMonth, today } from '../lib/format'
import type { AttendanceMonth, AttendanceRecord, Employee, LeaveRequest } from '../lib/types'
import { Badge, Card, Empty, Loadable, Modal, PageHeader, Table } from '../components/ui'
import { LeaveDates, LeaveName } from '../components/Leave'
import { MonthCalendar, MonthPicker } from '../components/MonthCalendar'
import { Pager } from '../components/Pager'
import { UsersRound } from 'lucide-react'

function Member({ person, onClose }: { person: Employee; onClose: () => void }) {
  const [month, setMonth] = useState(thisMonth())
  const view = useGet<AttendanceMonth>(`/team/attendance/${person.id}/month?month=${month}`)
  return (
    <Modal title={person.fullName} open onClose={onClose} wide>
      <div className="mb-4"><MonthPicker value={month} onChange={setMonth} /></div>
      <Loadable q={view}>{view.data && <MonthCalendar month={view.data} />}</Loadable>
    </Modal>
  )
}

export function Team() {
  const [page, setPage] = useState(0)
  const [open, setOpen] = useState<Employee | null>(null)
  const people = usePage<Employee>(`/employees?team=true&page=${page}&size=20`)
  const attendance = useGet<AttendanceRecord[]>(`/team/attendance?from=${today()}&to=${today()}`)
  const leave = useGet<LeaveRequest[]>(`/team/leave?from=${today()}&to=${addDays(today(), 30)}`)
  const upcoming = (leave.data ?? []).filter((l) => l.status === 'APPROVED' || l.status === 'PENDING')
  return (
    <>
      <PageHeader title="My team" subtitle="Everyone who reports to you, directly or through someone else." />
      <div className="grid items-start gap-4 lg:grid-cols-3">
        <Card title="People" className="lg:col-span-2">
          <Loadable q={people}>
            <Table
              rows={people.data?.items ?? []}
              rowKey={(e) => e.id}
              onRow={setOpen}
              empty={<Empty icon={UsersRound} title="Nobody reports to you yet">People appear here once HR sets you as their manager.</Empty>}
              columns={[
                { key: 'name', header: 'Name', cell: (e) => <>{e.fullName}<span className="block text-xs text-muted">{e.designation?.name ?? e.employeeCode}</span></> },
                { key: 'dept', header: 'Department', cell: (e) => e.department?.name ?? '—' },
                {
                  key: 'today',
                  header: 'Today',
                  cell: (e) => {
                    const r = attendance.data?.find((a) => a.employeeId === e.id)
                    return r ? <Badge status={r.status} /> : <span className="text-muted">No record</span>
                  },
                },
                { key: 'status', header: 'Status', cell: (e) => label(e.employmentStatus) },
              ]}
            />
            <Pager meta={people.data?.meta} onPage={setPage} />
          </Loadable>
        </Card>
        <Card title="Leave, next 30 days">
          <Loadable q={leave}>
            {upcoming.length ? (
              <ul className="space-y-4 text-sm">
                {upcoming.map((l) => (
                  <li key={l.id} className="flex justify-between gap-3">
                    <div>{l.employeeName}<div className="text-xs text-muted"><LeaveName name={l.leaveTypeName} color={l.color} /></div></div>
                    <div className="text-right"><LeaveDates request={l} />{l.status === 'PENDING' && <Badge status="PENDING" />}</div>
                  </li>
                ))}
              </ul>
            ) : <p className="text-sm text-muted">No leave planned.</p>}
          </Loadable>
        </Card>
      </div>
      {open && <Member person={open} onClose={() => setOpen(null)} />}
    </>
  )
}
