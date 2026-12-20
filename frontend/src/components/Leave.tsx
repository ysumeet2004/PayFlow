import { date, number } from '../lib/format'
import type { LeaveBalance, LeaveRequest } from '../lib/types'

export function LeaveDates({ request }: { request: LeaveRequest }) {
  return (
    <>
      {date(request.startDate)}{request.endDate !== request.startDate && <> – {date(request.endDate)}</>}
      <span className="block text-xs text-muted">{number(request.days, 1)} days{request.duration === 'HALF_DAY_FIRST' && ', first half'}{request.duration === 'HALF_DAY_SECOND' && ', second half'}</span>
    </>
  )
}

export function LeaveName({ name, color }: { name: string; color?: string }) {
  return <span className="inline-flex items-center gap-2"><span className="h-2 w-2 shrink-0 rounded-full" style={{ background: color || '#8f8f8f' }} aria-hidden />{name}</span>
}

export function Balances({ rows }: { rows: LeaveBalance[] }) {
  return (
    <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
      {rows.map((b) => (
        <div key={b.leaveTypeId} className="card p-5">
          <div className="text-sm"><LeaveName name={b.name} color={b.color} /></div>
          <div className="num mt-3 font-display text-3xl">{b.unlimited ? 'No limit' : number(b.available, 1)}</div>
          <div className="mt-2 text-xs text-muted">{number(b.consumed, 1)} used, {number(b.reserved, 1)} waiting for approval{Number(b.carriedForward) > 0 && `, ${number(b.carriedForward, 1)} carried over`}</div>
        </div>
      ))}
    </div>
  )
}
