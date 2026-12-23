import { useState } from 'react'
import { del, post, put } from '../lib/api'
import { useAct } from '../lib/act'
import { useAuth } from '../lib/auth'
import { useGet, useOrgOptions } from '../lib/hooks'
import { addDays, date, dateInZone, dateTime, toInstant, today } from '../lib/format'
import type { Announcement } from '../lib/types'
import { Badge, Card, Empty, Loadable, PageHeader, Tabs } from '../components/ui'
import { FormModal } from '../components/FormModal'
import { Megaphone } from 'lucide-react'

function Feed() {
  const { act, busy } = useAct()
  const feed = useGet<Announcement[]>('/me/announcements')
  return (
    <Loadable q={feed}>
      {feed.data?.length ? (
        <ul className="space-y-4">
          {feed.data.map((a) => (
            <li key={a.id}>
              <Card title={a.title} action={!a.read && <button className="btn btn-ghost" disabled={busy} onClick={() => act(() => post(`/me/announcements/${a.id}/read`))}>Mark as read</button>}>
                <p className="max-w-prose whitespace-pre-line text-sm">{a.body}</p>
                <p className="mt-4 text-xs text-muted">{[a.authorName, dateTime(a.publishedAt)].filter(Boolean).join(', ')}</p>
              </Card>
            </li>
          ))}
        </ul>
      ) : <Empty icon={Megaphone} title="No announcements">Company news from HR shows up here.</Empty>}
    </Loadable>
  )
}

function Manage() {
  const { act, busy } = useAct()
  const list = useGet<Announcement[]>('/announcements')
  const org = useOrgOptions()
  const [editing, setEditing] = useState<Announcement | 'new' | null>(null)
  return (
    <>
      <div className="mb-4 flex justify-end"><button className="btn btn-primary" onClick={() => setEditing('new')}>Write announcement</button></div>
      <Loadable q={list}>
        {list.data?.length ? (
          <ul className="space-y-4">
            {list.data.map((a) => (
              <li key={a.id}>
                <Card title={a.title} action={<Badge status={a.status} />}>
                  <p className="max-w-prose whitespace-pre-line text-sm text-muted">{a.body}</p>
                  <div className="mt-5 flex flex-wrap items-center justify-between gap-3">
                    <p className="text-xs text-muted">{a.audienceType === 'DEPARTMENT' ? a.departmentName : 'Everyone'}{a.publishedAt && `, published ${dateTime(a.publishedAt)}`}{a.expiresAt && `, hidden from ${date(a.expiresAt)}`}</p>
                    <div className="flex gap-2">
                      {a.status === 'DRAFT' && (
                        <>
                          <button className="btn btn-danger" disabled={busy} onClick={() => act(() => del(`/announcements/${a.id}?version=${a.version}`), 'Draft deleted')}>Delete</button>
                          <button className="btn btn-ghost" onClick={() => setEditing(a)}>Edit</button>
                          <button className="btn btn-primary" disabled={busy} onClick={() => act(() => post(`/announcements/${a.id}/publish`, { version: a.version }), 'Published')}>Publish</button>
                        </>
                      )}
                      {a.status === 'PUBLISHED' && <button className="btn btn-ghost" disabled={busy} onClick={() => act(() => post(`/announcements/${a.id}/archive`, { version: a.version }), 'Archived')}>Archive</button>}
                    </div>
                  </div>
                </Card>
              </li>
            ))}
          </ul>
        ) : <Empty icon={Megaphone} title="Nothing written yet" action={<button className="btn btn-primary" onClick={() => setEditing('new')}>Write announcement</button>}>Drafts stay private until you publish them to the whole company.</Empty>}
      </Loadable>
      {editing && (
        <FormModal
          title={editing === 'new' ? 'Write an announcement' : 'Edit draft'}
          intro="Saved as a draft. Publish it when you are ready."
          fields={[
            { name: 'title', label: 'Title', required: true, wide: true, maxLength: 160 },
            { name: 'body', label: 'Message', type: 'textarea', required: true, maxLength: 5000 },
            { name: 'audienceType', label: 'Who sees it', type: 'select', required: true, options: [{ value: 'COMPANY', label: 'Everyone' }, { value: 'DEPARTMENT', label: 'One department' }] },
            { name: 'departmentId', label: 'Department', type: 'select', required: true, options: org.departments, show: (v) => v.audienceType === 'DEPARTMENT' },
            { name: 'expires', label: 'Hide from', type: 'date', min: addDays(today(), 1) },
          ]}
          initial={editing === 'new' ? { audienceType: 'COMPANY' } : { ...editing, expires: dateInZone(editing.expiresAt) }}
          submitLabel="Save draft"
          done="Draft saved"
          onClose={() => setEditing(null)}
          onSubmit={({ expires, ...p }) => {
            const body = { ...p, expiresAt: toInstant(expires as string, '00:00') }
            return editing === 'new' ? post('/announcements', body) : put(`/announcements/${editing.id}`, { ...body, version: editing.version })
          }}
        />
      )}
    </>
  )
}

export function Announcements() {
  const manage = useAuth().has('announcement:manage')
  const [tab, setTab] = useState<'feed' | 'manage'>('feed')
  return (
    <>
      <PageHeader title="Announcements" />
      {manage && <Tabs tabs={[{ id: 'feed', label: 'For you' }, { id: 'manage', label: 'Write and manage' }]} value={tab} onChange={setTab} />}
      {tab === 'feed' ? <Feed /> : <Manage />}
    </>
  )
}
