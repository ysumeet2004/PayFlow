let zone: string | undefined

export function setZone(value: string | undefined) {
  zone = value
}

const grouping = (currency?: string) => (currency === 'INR' ? 'en-IN' : 'en-US')

export function money(value: string | number | null | undefined, currency = 'INR'): string {
  if (value === null || value === undefined || value === '') return '—'
  const n = typeof value === 'number' ? value : Number(value)
  if (Number.isNaN(n)) return String(value)
  return new Intl.NumberFormat(grouping(currency), { style: 'currency', currency, minimumFractionDigits: 2, maximumFractionDigits: 2 }).format(n)
}

export function number(value: string | number | null | undefined, digits = 0): string {
  if (value === null || value === undefined || value === '') return '—'
  return new Intl.NumberFormat('en-IN', { maximumFractionDigits: digits, minimumFractionDigits: digits }).format(Number(value))
}

export function date(value: string | null | undefined): string {
  if (!value) return '—'
  const day = value.length === 10
  return new Date(day ? value + 'T00:00:00Z' : value).toLocaleDateString('en-GB', { day: 'numeric', month: 'short', year: 'numeric', timeZone: day ? 'UTC' : zone }).replace(/ /g, '\u00a0')
}

export const roleNames: Record<string, string> = { COMPANY_ADMIN: 'Company admin', HR: 'HR', PAYROLL_ADMIN: 'Payroll admin', FINANCE: 'Finance', MANAGER: 'Manager', EMPLOYEE: 'Employee' }

export function dateTime(value: string | null | undefined): string {
  if (!value) return '—'
  return new Date(value).toLocaleString('en-GB', { day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit', timeZone: zone })
}

export function time(value: string | null | undefined, at = zone): string {
  if (!value) return '—'
  return new Date(value).toLocaleTimeString('en-GB', { hour: '2-digit', minute: '2-digit', timeZone: at })
}

export function label(code: string | null | undefined): string {
  if (!code) return '—'
  const s = code.replace(/_/g, ' ').toLowerCase()
  return s.charAt(0).toUpperCase() + s.slice(1)
}

export function dateInZone(value: string | Date | null | undefined): string {
  if (!value) return ''
  return new Intl.DateTimeFormat('en-CA', { timeZone: zone, year: 'numeric', month: '2-digit', day: '2-digit' }).format(new Date(value))
}

export function today(): string {
  return dateInZone(new Date())
}

export function thisMonth(): string {
  return today().slice(0, 7)
}

export function shiftMonth(month: string, by: number): string {
  const [y, m] = month.split('-').map(Number)
  return new Date(Date.UTC(y, m - 1 + by, 1)).toISOString().slice(0, 7)
}

export function monthName(month: string): string {
  return new Date(month + '-01T00:00:00Z').toLocaleDateString('en-GB', { month: 'long', year: 'numeric', timeZone: 'UTC' })
}

export function monthEnd(month: string): string {
  const [y, m] = month.split('-').map(Number)
  return new Date(Date.UTC(y, m, 0)).toISOString().slice(0, 10)
}

export function addDays(day: string, by: number): string {
  return new Date(Date.parse(day + 'T00:00:00Z') + by * 86_400_000).toISOString().slice(0, 10)
}

export function duration(minutes: number | null | undefined): string {
  if (!minutes) return '0h'
  const h = Math.floor(minutes / 60)
  const m = minutes % 60
  return m ? `${h}h ${m}m` : `${h}h`
}

function offsetAt(instant: number, at?: string): number {
  const parts = new Intl.DateTimeFormat('en-US', { timeZone: at, hourCycle: 'h23', year: 'numeric', month: 'numeric', day: 'numeric', hour: 'numeric', minute: 'numeric', second: 'numeric' }).formatToParts(new Date(instant))
  const part = (type: string) => Number(parts.find((p) => p.type === type)?.value)
  return Date.UTC(part('year'), part('month') - 1, part('day'), part('hour'), part('minute'), part('second')) - instant
}

export function toInstant(day: string | null | undefined, clock: string | null | undefined, at = zone): string | null {
  if (!day || !clock) return null
  const wall = Date.parse(`${day}T${clock}:00Z`)
  const first = wall - offsetAt(wall, at)
  return new Date(wall - offsetAt(first, at)).toISOString()
}

export function toClock(value: string | null | undefined, at = zone): string {
  return value ? time(value, at) : ''
}

export function shift(day: string, start: unknown, end: unknown, at?: string) {
  const from = typeof start === 'string' ? start : ''
  const to = typeof end === 'string' ? end : ''
  const overnight = !!from && !!to && to < from
  return { clockInAt: toInstant(day, from, at), clockOutAt: toInstant(overnight ? addDays(day, 1) : day, to, at) }
}

export function decisionNote(by: string | undefined, comment: string | undefined): string | undefined {
  return comment && (by ? `${by}: ${comment}` : comment)
}
