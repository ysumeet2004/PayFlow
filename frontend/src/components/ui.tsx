import { type ReactNode, type InputHTMLAttributes, type SelectHTMLAttributes, type TextareaHTMLAttributes, useEffect, useId, useRef } from 'react'
import clsx from 'clsx'
import { CircleCheck, Inbox, Lock, SearchX, type LucideIcon } from 'lucide-react'
import { ApiError } from '../lib/api'
import { label as human } from '../lib/format'

export function PageHeader({ title, subtitle, actions }: { title: string; subtitle?: ReactNode; actions?: ReactNode }) {
  return (
    <div className="mb-8 flex flex-wrap items-end justify-between gap-4">
      <div>
        <h1 className="text-3xl text-ink md:text-4xl">{title}</h1>
        {subtitle && <p className="mt-2 max-w-2xl text-sm text-muted">{subtitle}</p>}
      </div>
      {actions && <div className="flex flex-wrap gap-2">{actions}</div>}
    </div>
  )
}

export function Card({ title, action, children, className }: { title?: string; action?: ReactNode; children: ReactNode; className?: string }) {
  return (
    <section className={clsx('card p-5', className)}>
      {(title || action) && (
        <div className="mb-4 flex items-center justify-between gap-3">
          {title && <h2 className="text-lg text-ink">{title}</h2>}
          {action}
        </div>
      )}
      {children}
    </section>
  )
}

export function Stat({ label, value, hint, tone }: { label: string; value: ReactNode; hint?: ReactNode; tone?: 'good' | 'warn' | 'bad' }) {
  return (
    <div className="card p-5">
      <div className="text-xs uppercase tracking-wider text-muted">{label}</div>
      <div className={clsx('num mt-3 font-display text-3xl', tone === 'good' && 'text-good', tone === 'warn' && 'text-warn', tone === 'bad' && 'text-bad', !tone && 'text-ink')}>
        {value}
      </div>
      {hint && <div className="mt-2 text-xs text-muted">{hint}</div>}
    </div>
  )
}

const tones: Record<string, string> = {
  ACTIVE: 'good', APPROVED: 'good', PAID: 'good', COMPLETED: 'good', PUBLISHED: 'good', FINALIZED: 'good', VERIFIED: 'good', PRESENT: 'good',
  PENDING: 'warn', SUBMITTED: 'warn', DRAFT: 'warn', PROCESSING: 'warn', AUTHORIZED: 'warn', CALCULATED: 'warn', LOCKED: 'warn', GENERATED: 'warn',
  OPEN: 'warn', HALF_DAY: 'warn', ON_LEAVE: 'warn', NOTICE_PERIOD: 'warn', PENDING_REVIEW: 'warn', WARNING: 'warn', PARTIALLY_FAILED: 'warn',
  REJECTED: 'bad', FAILED: 'bad', CANCELLED: 'bad', VOID: 'bad', TERMINATED: 'bad', SUSPENDED: 'bad', ABSENT: 'bad', BLOCKING: 'bad', CLOSED: 'bad',
}

export function Badge({ status, children }: { status: string; children?: ReactNode }) {
  const tone = tones[status] ?? 'muted'
  return (
    <span
      className={clsx(
        'inline-flex items-center gap-1.5 whitespace-nowrap rounded-sm border px-2 py-0.5 text-xs',
        tone === 'good' && 'border-good/30 text-good',
        tone === 'warn' && 'border-warn/30 text-warn',
        tone === 'bad' && 'border-bad/30 text-bad',
        tone === 'muted' && 'border-line text-muted',
      )}
    >
      <span className="h-1.5 w-1.5 rounded-full bg-current" aria-hidden />
      {children ?? human(status)}
    </span>
  )
}

export function Field({ label, error, hint, children }: { label: string; error?: string; hint?: string; children: (id: string, describedBy?: string) => ReactNode }) {
  const id = useId()
  const note = error || hint ? `${id}-note` : undefined
  return (
    <div className="space-y-1.5">
      <label htmlFor={id} className="block text-sm text-ink">
        {label}
      </label>
      {children(id, note)}
      {hint && !error && <p id={note} className="text-xs text-muted">{hint}</p>}
      {error && <p id={note} className="text-xs text-bad">{error}</p>}
    </div>
  )
}

export function Input({ label, error, hint, ...props }: { label: string; error?: string; hint?: string } & InputHTMLAttributes<HTMLInputElement>) {
  return <Field label={label} error={error} hint={hint}>{(id, note) => <input id={id} className="field" aria-invalid={!!error} aria-describedby={note} {...props} />}</Field>
}

export function Select({ label, error, children, ...props }: { label: string; error?: string; children: ReactNode } & SelectHTMLAttributes<HTMLSelectElement>) {
  return (
    <Field label={label} error={error}>
      {(id, note) => (
        <select id={id} className="field" aria-invalid={!!error} aria-describedby={note} {...props}>
          {children}
        </select>
      )}
    </Field>
  )
}

export function TextArea({ label, error, ...props }: { label: string; error?: string } & TextareaHTMLAttributes<HTMLTextAreaElement>) {
  return <Field label={label} error={error}>{(id, note) => <textarea id={id} className="field" aria-invalid={!!error} aria-describedby={note} {...props} />}</Field>
}

export function ErrorNote({ error }: { error: unknown }) {
  if (!error) return null
  const message = error instanceof ApiError ? error.message : 'Something went wrong. Try again.'
  const fields = error instanceof ApiError ? error.errors : []
  return (
    <div role="alert" className="rounded-sm border border-bad/40 bg-bad/10 px-4 py-3 text-sm text-bad">
      <p>{message}</p>
      {fields.length > 0 && (
        <ul className="mt-1 list-disc pl-5">
          {fields.map((f) => (
            <li key={f.field + f.message}>
              {f.field}: {f.message}
            </li>
          ))}
        </ul>
      )}
    </div>
  )
}

type EmptyTone = 'neutral' | 'good' | 'locked' | 'search'
const toneIcon: Record<EmptyTone, LucideIcon> = { neutral: Inbox, good: CircleCheck, locked: Lock, search: SearchX }

export function Empty({ title, children, icon, tone = 'neutral', action, compact }: { title: string; children?: ReactNode; icon?: LucideIcon; tone?: EmptyTone; action?: ReactNode; compact?: boolean }) {
  const Icon = icon ?? toneIcon[tone]
  return (
    <div className={clsx('empty', `empty-${tone}`, compact && 'empty-compact')}>
      <span className="empty-mark" aria-hidden>
        <Icon className="h-5 w-5" strokeWidth={1.6} />
      </span>
      <p className="mt-9 font-display text-lg tracking-tight text-ink">{title}</p>
      {children && <div className="mt-1.5 max-w-md text-sm text-muted">{children}</div>}
      {action && <div className="mt-5 flex flex-wrap justify-center gap-2">{action}</div>}
    </div>
  )
}

export function Loading() {
  return (
    <div className="flex items-center gap-3 py-10 text-sm text-muted" role="status">
      <span className="h-4 w-4 animate-spin rounded-full border-2 border-line border-t-accent" aria-hidden />
      Loading
    </div>
  )
}

export type Column<T> = { key: string; header: string; cell: (row: T) => ReactNode; align?: 'right'; className?: string }

export function Table<T>({ rows, columns, rowKey, empty, onRow }: { rows: T[]; columns: Column<T>[]; rowKey: (row: T) => string; empty?: ReactNode; onRow?: (row: T) => void }) {
  if (rows.length === 0) return <>{empty ?? <Empty title="Nothing here yet" />}</>
  return (
    <div className="overflow-x-auto">
      <table className="w-full border-collapse text-sm">
        <thead>
          <tr className="border-b border-line text-left text-xs uppercase tracking-wider text-muted">
            {columns.map((c) => (
              <th key={c.key} scope="col" className={clsx('px-3 py-2.5 font-medium', c.align === 'right' && 'text-right')}>
                {c.header}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {rows.map((row) => (
            <tr
              key={rowKey(row)}
              className={clsx('border-b border-line/60 last:border-0', onRow && 'cursor-pointer hover:bg-raised')}
              tabIndex={onRow ? 0 : undefined}
              onClick={onRow ? () => onRow(row) : undefined}
              onKeyDown={
                onRow
                  ? (e) => {
                      if (e.target !== e.currentTarget || (e.key !== 'Enter' && e.key !== ' ')) return
                      e.preventDefault()
                      onRow(row)
                    }
                  : undefined
              }
            >
              {columns.map((c) => (
                <td key={c.key} className={clsx('px-3 py-3 align-middle', c.align === 'right' && 'num text-right', c.className)}>
                  {c.cell(row)}
                </td>
              ))}
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  )
}

export function Modal({ title, open, onClose, children, wide }: { title: string; open: boolean; onClose: () => void; children: ReactNode; wide?: boolean }) {
  return open ? <Dialog title={title} onClose={onClose} wide={wide}>{children}</Dialog> : null
}

function Dialog({ title, onClose, children, wide }: { title: string; onClose: () => void; children: ReactNode; wide?: boolean }) {
  const ref = useRef<HTMLDialogElement>(null)
  const heading = useId()
  useEffect(() => {
    const dialog = ref.current
    dialog?.showModal()
    return () => dialog?.close()
  }, [])
  return (
    <dialog
      ref={ref}
      aria-labelledby={heading}
      className={clsx('card m-auto max-h-[90vh] w-[calc(100vw-2rem)] overflow-y-auto p-0 text-ink', wide ? 'max-w-4xl' : 'max-w-lg')}
      onCancel={(e) => {
        e.preventDefault()
        onClose()
      }}
    >
      <div className="p-6">
        <div className="mb-5 flex items-center justify-between gap-4">
          <h2 id={heading} className="text-xl">{title}</h2>
          <button type="button" className="btn btn-ghost min-h-9 px-3" onClick={onClose}>Close</button>
        </div>
        {children}
      </div>
    </dialog>
  )
}

export function Tabs<T extends string>({ tabs, value, onChange }: { tabs: { id: T; label: string; count?: number }[]; value: T; onChange: (id: T) => void }) {
  return (
    <div className="mb-6 flex gap-1 overflow-x-auto border-b border-line" role="group" aria-label="Sections">
      {tabs.map((t) => (
        <button
          key={t.id}
          type="button"
          aria-pressed={t.id === value}
          onClick={() => onChange(t.id)}
          className={clsx('min-h-11 whitespace-nowrap border-b-2 px-3 text-sm transition-colors', t.id === value ? 'border-accent text-ink' : 'border-transparent text-muted hover:text-ink')}
        >
          {t.label}
          {!!t.count && <span className="num ml-2 rounded-full bg-raised px-1.5 py-0.5 text-xs text-accent">{t.count}</span>}
        </button>
      ))}
    </div>
  )
}

export function Facts({ items }: { items: [string, ReactNode][] }) {
  return (
    <dl className="grid gap-x-6 gap-y-4 sm:grid-cols-2">
      {items.map(([k, v]) => (
        <div key={k} className="min-w-0">
          <dt className="text-xs text-muted">{k}</dt>
          <dd className="mt-0.5 break-words text-sm">{v === null || v === undefined || v === '' ? '—' : v}</dd>
        </div>
      ))}
    </dl>
  )
}

type QueryState = { isLoading: boolean; error: unknown; refetch?: () => unknown }

export function Loadable({ q, children }: { q: QueryState; children: ReactNode }) {
  if (q.isLoading) return <Loading />
  if (q.error) {
    const status = q.error instanceof ApiError ? q.error.status : 0
    if (status === 403) return <Empty tone="locked" title="You do not have access to this">Ask a company admin if you need it.</Empty>
    if (status === 404) return <Empty tone="search" title="Not found">It may have been removed, or the link is wrong.</Empty>
    return (
      <div className="space-y-3">
        <ErrorNote error={q.error} />
        {q.refetch && <button className="btn btn-ghost" onClick={() => q.refetch?.()}>Try again</button>}
      </div>
    )
  }
  return <>{children}</>
}
