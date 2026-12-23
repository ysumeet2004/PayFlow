import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { get, post } from '../lib/api'
import { dateTime } from '../lib/format'
import { Empty, Loading } from './ui'

type Notification = { id: string; type: string; title: string; message: string; readAt?: string; createdAt: string }
type Inbox = { unreadCount: number; items: Notification[] }

export function NotificationsPanel({ onClose }: { onClose: () => void }) {
  const qc = useQueryClient()
  const inbox = useQuery({ queryKey: ['notifications', 'all'], queryFn: () => get<Inbox>('/me/notifications') })
  const refresh = () => qc.invalidateQueries({ queryKey: ['notifications'] })
  const read = useMutation({ mutationFn: (id: string) => post(`/me/notifications/${id}/read`), onSuccess: refresh })
  const readAll = useMutation({ mutationFn: () => post('/me/notifications/read-all'), onSuccess: refresh })

  return (
    <div className="absolute right-4 top-16 z-40 w-[min(26rem,calc(100vw-2rem))] card shadow-2xl" role="dialog" aria-label="Notifications">
      <div className="flex items-center justify-between border-b border-line px-4 py-3">
        <span className="text-sm text-ink">Notifications</span>
        <div className="flex gap-2">
          <button className="btn btn-ghost min-h-8 px-2 text-xs" onClick={() => readAll.mutate()} disabled={!inbox.data?.unreadCount}>
            Mark all read
          </button>
          <button className="btn btn-ghost min-h-8 px-2 text-xs" onClick={onClose}>
            Close
          </button>
        </div>
      </div>
      <div className="max-h-[60vh] overflow-y-auto">
        {inbox.isLoading && <div className="px-4"><Loading /></div>}
        {inbox.data?.items.length === 0 && <div className="p-4"><Empty tone="good" compact title="You are all caught up">Approvals and payroll updates show up here.</Empty></div>}
        <ul>
          {inbox.data?.items.map((n) => (
            <li key={n.id} className="border-b border-line/60 last:border-0">
              <button className="block w-full px-4 py-3 text-left hover:bg-raised" onClick={() => !n.readAt && read.mutate(n.id)}>
                <div className="flex items-start gap-2">
                  {!n.readAt && <span className="mt-1.5 h-2 w-2 shrink-0 rounded-full bg-accent" aria-label="Unread" />}
                  <div className="min-w-0">
                    <div className="text-sm text-ink">{n.title}</div>
                    <div className="mt-0.5 text-sm text-muted">{n.message}</div>
                    <div className="mt-1 text-xs text-muted">{dateTime(n.createdAt)}</div>
                  </div>
                </div>
              </button>
            </li>
          ))}
        </ul>
      </div>
    </div>
  )
}
