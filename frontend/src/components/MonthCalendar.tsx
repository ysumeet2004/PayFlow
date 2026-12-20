import { ChevronLeft, ChevronRight } from 'lucide-react'
import clsx from 'clsx'
import type { AttendanceDay, AttendanceMonth } from '../lib/types'
import { date, duration, label, monthName, shiftMonth, time, today } from '../lib/format'
import { Stat } from './ui'

const weekdays = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun']
const colors: Record<string, string> = { PRESENT: 'text-good', ABSENT: 'text-bad', HALF_DAY: 'text-warn', ON_LEAVE: 'text-accent', HOLIDAY: 'text-muted', WEEKEND: 'text-muted' }

export function MonthPicker({ value, onChange }: { value: string; onChange: (month: string) => void }) {
  return (
    <div className="flex items-center gap-2">
      <button className="btn btn-ghost px-3" aria-label="Previous month" onClick={() => onChange(shiftMonth(value, -1))}><ChevronLeft className="h-4 w-4" /></button>
      <span className="min-w-36 text-center text-sm" aria-live="polite">{monthName(value)}</span>
      <button className="btn btn-ghost px-3" aria-label="Next month" onClick={() => onChange(shiftMonth(value, 1))}><ChevronRight className="h-4 w-4" /></button>
    </div>
  )
}

function caption(day: AttendanceDay): string {
  if (day.record) return label(day.record.status)
  if (day.holiday) return day.holiday
  if (!day.employed) return ''
  return day.workingDay && day.date < today() ? 'No record' : ''
}

export function MonthCalendar({ month, onDay }: { month: AttendanceMonth; onDay?: (day: AttendanceDay) => void }) {
  const lead = month.days.length ? (new Date(month.days[0].date + 'T00:00:00Z').getUTCDay() + 6) % 7 : 0
  const t = month.totals
  return (
    <div className="space-y-4">
      <div className="grid grid-cols-2 gap-4 lg:grid-cols-4">
        <Stat label="Present" value={t.present ?? 0} hint={`${t.scheduledDays ?? 0} scheduled days`} />
        <Stat label="On leave" value={t.onLeave ?? 0} hint={`${t.halfDay ?? 0} half days`} />
        <Stat label="Absent" value={t.absent ?? 0} tone={t.absent ? 'bad' : undefined} hint={`${t.unmarked ?? 0} without a record`} />
        <Stat label="Worked" value={duration(t.workedMinutes)} hint={`${duration(t.overtimeMinutes)} overtime`} />
      </div>
      <div className="card overflow-x-auto p-3">
        <div className="grid min-w-[42rem] grid-cols-7 gap-1">
          {weekdays.map((w) => <div key={w} className="px-2 py-1 text-xs text-muted">{w}</div>)}
          {Array.from({ length: lead }, (_, i) => <div key={'lead' + i} />)}
          {month.days.map((d) => {
            const body = (
              <>
                <span className={clsx('num text-xs', d.date === today() ? 'rounded-sm bg-accent px-1.5 py-0.5 text-accent-ink' : 'text-muted')}>{Number(d.date.slice(8))}</span>
                <span className={clsx('mt-1.5 block truncate text-xs', d.record ? colors[d.record.status] : 'text-muted')}>{caption(d)}</span>
                {d.record?.clockInAt && <span className="num block truncate text-xs text-muted">{time(d.record.clockInAt, month.timezone)} – {time(d.record.clockOutAt, month.timezone)}</span>}
              </>
            )
            const look = clsx('flex h-20 w-full flex-col items-start rounded-sm border p-2 text-left', d.workingDay ? 'border-line bg-bg' : 'border-transparent bg-raised/40', !d.employed && 'opacity-40')
            return onDay && d.employed && d.date <= today() ? (
              <button key={d.date} className={clsx(look, 'cursor-pointer transition-colors hover:border-accent')} aria-label={`${date(d.date)} ${caption(d)}`} onClick={() => onDay(d)}>{body}</button>
            ) : (
              <div key={d.date} className={look}>{body}</div>
            )
          })}
        </div>
      </div>
      {month.scheduleName && <p className="text-xs text-muted">Schedule: {month.scheduleName}</p>}
    </div>
  )
}
