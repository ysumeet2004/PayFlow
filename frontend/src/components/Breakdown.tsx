import { money } from '../lib/format'
import type { Breakdown } from '../lib/types'

export type Line = { name: string; amount: string; note?: string }

export function LineGroup({ title, lines, currency }: { title: string; lines: Line[]; currency: string }) {
  if (!lines.length) return null
  return (
    <div>
      <h3 className="mb-1 text-xs text-muted">{title}</h3>
      <ul>
        {lines.map((l, i) => (
          <li key={l.name + i} className="flex justify-between gap-4 border-b border-line/60 py-2 text-sm">
            <span>{l.name}{l.note && <span className="block text-xs text-muted">{l.note}</span>}</span>
            <span className="num whitespace-nowrap">{money(l.amount, currency)}</span>
          </li>
        ))}
      </ul>
    </div>
  )
}

export function BreakdownTable({ value, currency }: { value: Breakdown; currency: string }) {
  const of = (kind: string) => value.lines.filter((l) => l.kind === kind).map((l) => ({ name: l.name, amount: l.monthlyAmount }))
  return (
    <div className="space-y-5">
      <LineGroup title="Earnings" lines={of('EARNING')} currency={currency} />
      <LineGroup title="Deductions" lines={of('DEDUCTION')} currency={currency} />
      <LineGroup title="Paid by the company" lines={of('EMPLOYER_CONTRIBUTION')} currency={currency} />
      <div className="flex items-end justify-between rounded-sm bg-raised px-4 py-3">
        <span className="text-sm text-muted">Net pay each month</span>
        <span className="num font-display text-2xl text-accent">{money(value.netPay, currency)}</span>
      </div>
    </div>
  )
}
