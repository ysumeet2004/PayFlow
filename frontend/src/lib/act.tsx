import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import clsx from 'clsx'
import { ApiError, download } from './api'

type Toast = { id: number; text: string; bad: boolean }
type Notify = (text: string, bad?: boolean) => void

const ToastContext = createContext<Notify>(() => undefined)
let sequence = 0

export function errorText(error: unknown): string {
  if (!(error instanceof ApiError)) return 'Something went wrong. Try again.'
  const details = error.errors.map((e) => (/^(row|items|rows)\b/.test(e.field) ? `${e.field} ${e.message}` : e.message)).join('. ')
  return details ? `${error.message}: ${details}` : error.message
}

export function ToastProvider({ children }: { children: ReactNode }) {
  const [toasts, setToasts] = useState<Toast[]>([])
  const notify = useCallback<Notify>((text, bad = false) => {
    const id = ++sequence
    setToasts((all) => [...all.slice(-2), { id, text, bad }])
    setTimeout(() => setToasts((all) => all.filter((t) => t.id !== id)), bad ? 8000 : 4000)
  }, [])
  const layer = useRef<HTMLDivElement>(null)
  useEffect(() => {
    const element = layer.current
    if (element?.matches(':popover-open')) element.hidePopover()
    if (toasts.length) element?.showPopover()
  }, [toasts])
  return (
    <ToastContext.Provider value={notify}>
      {children}
      <div ref={layer} popover="manual" className="pointer-events-none fixed inset-auto bottom-4 right-4 m-0 w-[min(24rem,calc(100vw-2rem))] space-y-2 border-0 bg-transparent p-0 text-ink" aria-live="polite">
        {toasts.map((t) => (
          <div key={t.id} role={t.bad ? 'alert' : undefined} className={clsx('card pointer-events-auto bg-raised px-4 py-3 text-sm shadow-xl', t.bad && 'border-bad/50 text-bad')}>{t.text}</div>
        ))}
      </div>
    </ToastContext.Provider>
  )
}

export const useToast = () => useContext(ToastContext)

export function useAct() {
  const toast = useToast()
  const client = useQueryClient()
  const { mutate, isPending } = useMutation({
    mutationFn: ({ run }: { run: () => Promise<unknown>; done?: string }) => run(),
    onSuccess: async (_result, { done }) => {
      await client.invalidateQueries()
      if (done) toast(done)
    },
    onError: (error) => {
      toast(errorText(error), true)
      return client.invalidateQueries()
    },
  })
  return useMemo(() => ({ busy: isPending, act: (run: () => Promise<unknown>, done?: string) => mutate({ run, done }) }), [mutate, isPending])
}

export function useDownload() {
  const toast = useToast()
  const [busy, setBusy] = useState(false)
  const start = async (path: string) => {
    setBusy(true)
    try {
      await download(path)
    } catch (error) {
      toast(errorText(error), true)
    } finally {
      setBusy(false)
    }
  }
  return { busy, download: start }
}
