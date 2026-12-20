import { useState, type FormEvent, type ReactNode } from 'react'
import { useQueryClient } from '@tanstack/react-query'
import clsx from 'clsx'
import { ApiError } from '../lib/api'
import { useToast } from '../lib/act'
import { ErrorNote, Field, Modal } from './ui'

export type Value = string | boolean | string[]
export type Values = Record<string, Value>
export type Payload = Record<string, unknown>
export type Option = { value: string; label: string }
export type FieldDef = {
  name: string
  label: string
  type?: 'text' | 'email' | 'tel' | 'date' | 'time' | 'month' | 'int' | 'decimal' | 'select' | 'textarea' | 'checkbox' | 'checks' | 'color' | 'password'
  options?: Option[]
  required?: boolean
  hint?: string
  wide?: boolean
  min?: string | number
  max?: string | number
  maxLength?: number
  placeholder?: string
  show?: (values: Values) => boolean
}

export function initialValues(fields: FieldDef[], source: object = {}): Values {
  const from = source as Record<string, unknown>
  return Object.fromEntries(
    fields.map((f) => {
      const value = from[f.name]
      if (f.type === 'checkbox') return [f.name, value === true]
      if (f.type === 'checks') return [f.name, Array.isArray(value) ? (value as string[]) : []]
      return [f.name, value === null || value === undefined ? '' : String(value)]
    }),
  )
}

export function toPayload(fields: FieldDef[], values: Values): Payload {
  return Object.fromEntries(
    fields.map((f) => {
      const value = values[f.name]
      if ((f.show && !f.show(values)) || value === '' || value === undefined) return [f.name, null]
      return [f.name, f.type === 'int' ? Number(value) : typeof value === 'string' ? value.trim() : value]
    }),
  )
}

export function FormFields({ fields, values, onChange, error }: { fields: FieldDef[]; values: Values; onChange: (values: Values) => void; error?: unknown }) {
  const fieldError = (name: string) => (error instanceof ApiError ? error.fieldError(name) : undefined)
  const set = (name: string, value: Value) => onChange({ ...values, [name]: value })
  return (
    <div className="grid gap-4 sm:grid-cols-2">
      {fields.filter((f) => !f.show || f.show(values)).map((f) => {
        const value = values[f.name] ?? (f.type === 'checkbox' ? false : f.type === 'checks' ? [] : '')
        const wide = f.wide || f.type === 'textarea' || f.type === 'checks' || f.type === 'checkbox'
        if (f.type === 'checkbox') {
          return (
            <label key={f.name} className="flex min-h-10 items-start gap-3 text-sm sm:col-span-2">
              <input type="checkbox" className="mt-0.5 h-4 w-4 accent-accent" checked={value === true} onChange={(e) => set(f.name, e.target.checked)} />
              <span>{f.label}{f.hint && <span className="mt-0.5 block text-xs text-muted">{f.hint}</span>}</span>
            </label>
          )
        }
        if (f.type === 'checks') {
          const chosen = value as string[]
          return (
            <fieldset key={f.name} className="sm:col-span-2">
              <legend className="mb-2 text-sm">{f.label}</legend>
              <div className="flex flex-wrap gap-x-5 gap-y-1">
                {f.options?.map((o) => (
                  <label key={o.value} className="flex min-h-9 items-center gap-2 text-sm">
                    <input type="checkbox" className="h-4 w-4 accent-accent" checked={chosen.includes(o.value)} onChange={(e) => set(f.name, e.target.checked ? [...chosen, o.value] : chosen.filter((c) => c !== o.value))} />
                    {o.label}
                  </label>
                ))}
              </div>
              {fieldError(f.name) && <p className="mt-1 text-xs text-bad">{fieldError(f.name)}</p>}
            </fieldset>
          )
        }
        const common = { className: 'field', required: f.required, 'aria-invalid': !!fieldError(f.name), value: value as string, onChange: (e: { target: { value: string } }) => set(f.name, e.target.value) }
        return (
          <div key={f.name} className={clsx(wide && 'sm:col-span-2')}>
            <Field label={f.required ? f.label : `${f.label} (optional)`} hint={f.hint} error={fieldError(f.name)}>
              {(id, note) =>
                f.type === 'select' ? (
                  <select id={id} aria-describedby={note} {...common}>
                    <option value="">{f.placeholder ?? (f.required ? 'Choose' : 'None')}</option>
                    {f.options?.map((o) => <option key={o.value} value={o.value}>{o.label}</option>)}
                  </select>
                ) : f.type === 'textarea' ? (
                  <textarea id={id} aria-describedby={note} maxLength={f.maxLength ?? 500} {...common} />
                ) : (
                  <input
                    id={id}
                    aria-describedby={note}
                    {...common}
                    type={f.type === 'int' ? 'number' : f.type === 'decimal' ? 'text' : (f.type ?? 'text')}
                    inputMode={f.type === 'decimal' ? 'decimal' : undefined}
                    pattern={f.type === 'decimal' ? '-?[0-9]+([.][0-9]{1,4})?' : undefined}
                    title={f.type === 'decimal' ? 'A number such as 1200.50' : undefined}
                    min={f.min}
                    max={f.max}
                    maxLength={f.maxLength}
                    placeholder={f.placeholder}
                  />
                )
              }
            </Field>
          </div>
        )
      })}
    </div>
  )
}

type FormProps = {
  fields: FieldDef[]
  initial?: object
  submitLabel?: string
  danger?: boolean
  done?: string
  onSubmit: (payload: Payload, values: Values) => Promise<unknown>
  onDone?: () => void
  onCancel?: () => void
  children?: ReactNode | ((values: Values) => ReactNode)
}

export function Form({ fields, initial, submitLabel = 'Save', danger, done, onSubmit, onDone, onCancel, children }: FormProps) {
  const [values, setValues] = useState(() => initialValues(fields, initial))
  const [send] = useState(() => onSubmit)
  const [error, setError] = useState<unknown>(null)
  const [busy, setBusy] = useState(false)
  const toast = useToast()
  const client = useQueryClient()

  async function submit(e: FormEvent) {
    e.preventDefault()
    setBusy(true)
    setError(null)
    try {
      await send(toPayload(fields, values), values)
      await client.invalidateQueries()
      if (done) toast(done)
      onDone?.()
    } catch (err) {
      setError(err)
      void client.invalidateQueries()
    } finally {
      setBusy(false)
    }
  }

  return (
    <form onSubmit={submit} className="space-y-5">
      <FormFields fields={fields} values={values} onChange={setValues} error={error} />
      {typeof children === 'function' ? children(values) : children}
      <ErrorNote error={error} />
      <div className="flex justify-end gap-2">
        {onCancel && <button type="button" className="btn btn-ghost" onClick={onCancel}>Cancel</button>}
        <button className={clsx('btn', danger ? 'btn-danger' : 'btn-primary')} disabled={busy}>{busy ? 'Working' : submitLabel}</button>
      </div>
    </form>
  )
}

export function FormModal({ title, intro, onClose, wide, ...form }: FormProps & { title: string; intro?: ReactNode; onClose: () => void; wide?: boolean }) {
  return (
    <Modal title={title} open onClose={onClose} wide={wide}>
      {intro && <div className="mb-5 text-sm text-muted">{intro}</div>}
      <Form {...form} onDone={() => { form.onDone?.(); onClose() }} onCancel={onClose} />
    </Modal>
  )
}

export const options = (...codes: string[]): Option[] => codes.map((value) => ({ value, label: value.charAt(0) + value.slice(1).replace(/_/g, ' ').toLowerCase() }))
