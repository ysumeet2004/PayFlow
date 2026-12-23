import { useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { post } from '../../lib/api'
import { errorText } from '../../lib/act'
import { useGet } from '../../lib/hooks'
import { date, dateTime, decisionNote, label, number, today } from '../../lib/format'
import type { LeaveBalance, LeaveEntry, LeaveQuote, LeaveRequest, LeaveType } from '../../lib/types'
import { Badge, Card, Empty, Loadable, PageHeader, Table, Tabs } from '../../components/ui'
import { FormModal, type FieldDef, type Values } from '../../components/FormModal'
import { Balances, LeaveDates, LeaveName } from '../../components/Leave'
import { TreePalm, History } from 'lucide-react'

const durations = [{ value: 'FULL_DAY', label: 'Full day' }, { value: 'HALF_DAY_FIRST', label: 'First half' }, { value: 'HALF_DAY_SECOND', label: 'Second half' }]

function Quote({ values, types }: { values: Values; types: LeaveType[] }) {
  const { leaveTypeId, startDate, endDate, duration } = values as Record<string, string>
  const single = startDate === endDate && types.find((t) => t.id === leaveTypeId)?.allowHalfDay
  const body = { leaveTypeId, startDate, endDate, duration: single ? duration || 'FULL_DAY' : 'FULL_DAY', reason: 'Preview' }
  const ready = !!leaveTypeId && !!startDate && !!endDate && endDate >= startDate
  const quote = useQuery({ queryKey: ['leave-quote', body], queryFn: () => post<LeaveQuote>('/me/leave/requests/quote', body), enabled: ready, retry: false })
  if (!ready) return null
  if (quote.error) return <p className="text-sm text-bad">{errorText(quote.error)}</p>
  if (!quote.data) return <p className="text-sm text-muted">Checking your balance</p>
  const q = quote.data
  return (
    <div className="rounded-sm bg-raised px-4 py-3 text-sm" aria-live="polite">
      <p>{number(q.days, 1)} working {Number(q.days) === 1 ? 'day' : 'days'}{!q.balance.unlimited && `, leaving ${number(q.balanceAfter, 1)} days`}</p>
      {q.problems.map((p) => <p key={p} className="mt-1 text-bad">{p}</p>)}
    </div>
  )
}

export function MyLeave() {
  const year = Number(today().slice(0, 4))
  const [tab, setTab] = useState<'requests' | 'history'>('requests')
  const [asking, setAsking] = useState(false)
  const [cancelling, setCancelling] = useState<LeaveRequest | null>(null)
  const balances = useGet<LeaveBalance[]>('/me/leave/balances?year=' + year)
  const requests = useGet<LeaveRequest[]>('/me/leave/requests')
  const ledger = useGet<LeaveEntry[]>(tab === 'history' && '/me/leave/ledger?year=' + year)
  const types = useGet<LeaveType[]>('/leave-types')
  const list = types.data ?? []
  const fields: FieldDef[] = [
    { name: 'leaveTypeId', label: 'Type', type: 'select', required: true, wide: true, options: list.map((t) => ({ value: t.id, label: t.paid ? t.name : `${t.name} (unpaid)` })) },
    { name: 'startDate', label: 'From', type: 'date', required: true },
    { name: 'endDate', label: 'To', type: 'date', required: true },
    { name: 'duration', label: 'Part of day', type: 'select', required: true, options: durations, show: (v) => !!v.startDate && v.startDate === v.endDate && !!list.find((t) => t.id === v.leaveTypeId)?.allowHalfDay },
    { name: 'reason', label: 'Reason', type: 'textarea', required: true },
  ]

  return (
    <>
      <PageHeader title="My leave" subtitle={`Balances for ${year}.`} actions={<button className="btn btn-primary" onClick={() => setAsking(true)}>Request leave</button>} />
      <Loadable q={balances}><Balances rows={balances.data ?? []} /></Loadable>
      <div className="mt-10">
        <Tabs tabs={[{ id: 'requests', label: 'Requests' }, { id: 'history', label: 'Balance history' }]} value={tab} onChange={setTab} />
        {tab === 'requests' ? (
          <Loadable q={requests}>
            <Card>
              <Table
                rows={requests.data ?? []}
                rowKey={(r) => r.id}
                empty={<Empty icon={TreePalm} title="No leave requested yet">Your requests and their approvals are tracked here.</Empty>}
                columns={[
                  { key: 'type', header: 'Type', cell: (r) => <LeaveName name={r.leaveTypeName} color={r.color} /> },
                  { key: 'dates', header: 'Dates', cell: (r) => <LeaveDates request={r} /> },
                  { key: 'reason', header: 'Reason', cell: (r) => <>{r.reason}{(r.decisionComment || r.cancelReason) && <span className="block text-xs text-muted">{r.cancelReason ?? decisionNote(r.approverName, r.decisionComment)}</span>}</> },
                  { key: 'status', header: 'Status', cell: (r) => <Badge status={r.status} /> },
                  { key: 'act', header: '', align: 'right', cell: (r) => (r.status === 'PENDING' || (r.status === 'APPROVED' && r.startDate > today())) && <button className="btn btn-ghost" onClick={() => setCancelling(r)}>Cancel</button> },
                ]}
              />
            </Card>
          </Loadable>
        ) : (
          <Loadable q={ledger}>
            <Card>
              <Table
                rows={ledger.data ?? []}
                rowKey={(e) => e.id}
                empty={<Empty icon={History} title="No balance changes this year" />}
                columns={[
                  { key: 'at', header: 'When', cell: (e) => dateTime(e.createdAt) },
                  { key: 'type', header: 'Leave', cell: (e) => list.find((t) => t.id === e.leaveTypeId)?.name ?? '—' },
                  { key: 'entry', header: 'Change', cell: (e) => <>{label(e.entryType)}{e.reason && <span className="block text-xs text-muted">{e.reason}</span>}</> },
                  { key: 'days', header: 'Days', align: 'right', cell: (e) => <span className={Number(e.days) < 0 ? 'text-bad' : 'text-good'}>{Number(e.days) > 0 && '+'}{number(e.days, 2)}</span> },
                ]}
              />
            </Card>
          </Loadable>
        )}
      </div>
      {asking && (
        <FormModal title="Request leave" fields={fields} initial={{ duration: 'FULL_DAY' }} submitLabel="Send request" done="Leave requested" onClose={() => setAsking(false)} onSubmit={(p) => post('/me/leave/requests', { ...p, duration: p.duration ?? 'FULL_DAY' })}>
          {(values) => <Quote values={values} types={list} />}
        </FormModal>
      )}
      {cancelling && (
        <FormModal title="Cancel this leave?" intro={`${cancelling.leaveTypeName} from ${date(cancelling.startDate)}. The days go back to your balance.`} fields={[{ name: 'reason', label: 'Reason', type: 'textarea' }]} submitLabel="Cancel leave" danger done="Leave cancelled" onClose={() => setCancelling(null)} onSubmit={(p) => post(`/me/leave/requests/${cancelling.id}/cancel`, { ...p, version: cancelling.version })} />
      )}
    </>
  )
}
