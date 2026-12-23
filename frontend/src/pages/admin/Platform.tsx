import { useState } from 'react'
import { ApiError, post } from '../../lib/api'
import { useGet } from '../../lib/hooks'
import { timezoneOptions } from '../../lib/fields'
import { date, dateTime, label } from '../../lib/format'
import type { DataKeyStatus, PlatformCompany, PlatformEvent, PlatformOverview } from '../../lib/types'
import { Badge, Card, Empty, Input, Loadable, Modal, PageHeader, Stat, Table, Tabs } from '../../components/ui'
import { FormModal, options } from '../../components/FormModal'
import { Pager } from '../../components/Pager'
import { InviteLink } from '../../components/Invitations'
import { Building2, History, KeyRound } from 'lucide-react'

function Companies() {
  const companies = useGet<PlatformCompany[]>('/platform/companies')
  const [dialog, setDialog] = useState<'new' | PlatformCompany | null>(null)
  const [link, setLink] = useState<string | null>(null)
  const [search, setSearch] = useState('')
  const [page, setPage] = useState(0)
  const found = (companies.data ?? []).filter((c) => c.displayName.toLowerCase().includes(search.trim().toLowerCase()))
  const size = 20
  return (
    <Card title="Companies" action={<button className="btn btn-primary" onClick={() => setDialog('new')}>Add company</button>}>
      <div className="mb-5 max-w-sm"><Input label="Search" type="search" value={search} onChange={(e) => { setSearch(e.target.value); setPage(0) }} /></div>
      <Loadable q={companies}>
        <Table
          rows={found.slice(page * size, (page + 1) * size)}
          rowKey={(c) => c.id}
          empty={<Empty icon={search ? undefined : Building2} tone={search ? 'search' : 'neutral'} title={search ? 'No company matches' : 'No companies yet'}>{search ? 'Try another name.' : 'Companies appear here as soon as they register.'}</Empty>}
          columns={[
            { key: 'n', header: 'Company', cell: (c) => <>{c.displayName}<span className="block text-xs text-muted">{c.countryCode}, {c.currency}</span></> },
            { key: 'm', header: 'Members', align: 'right', cell: (c) => c.memberCount },
            { key: 'o', header: 'Setup', cell: (c) => label(c.onboardingStatus) },
            { key: 'd', header: 'Created', cell: (c) => date(c.createdAt) },
            { key: 's', header: 'Status', cell: (c) => <Badge status={c.status} /> },
            { key: 'act', header: '', align: 'right', cell: (c) => <button className="btn btn-ghost" onClick={() => setDialog(c)} aria-label={`Change status of ${c.displayName}`}>Change status</button> },
          ]}
        />
        <Pager meta={{ page, size, totalElements: found.length, totalPages: Math.ceil(found.length / size) }} onPage={setPage} />
      </Loadable>
      {dialog === 'new' && (
        <FormModal
          title="Add a company"
          intro="You get an invitation link to send to its first admin."
          fields={[
            { name: 'displayName', label: 'Company name', required: true, wide: true, maxLength: 120 },
            { name: 'countryCode', label: 'Country code', required: true, maxLength: 2 },
            { name: 'currency', label: 'Currency', required: true, maxLength: 3 },
            { name: 'timezone', label: 'Time zone', type: 'select', required: true, wide: true, options: timezoneOptions },
            { name: 'adminName', label: 'Admin name', required: true, maxLength: 120 },
            { name: 'adminEmail', label: 'Admin email', type: 'email', required: true },
          ]}
          initial={{ countryCode: 'IN', currency: 'INR', timezone: 'Asia/Kolkata' }}
          submitLabel="Add company"
          onClose={() => setDialog(null)}
          onSubmit={async (p) => setLink((await post<{ inviteUrl: string }>('/platform/companies', p)).inviteUrl)}
        />
      )}
      {dialog && dialog !== 'new' && <FormModal title={`Status of ${dialog.displayName}`} intro="Suspending or closing a company locks out everyone in it straight away." fields={[{ name: 'status', label: 'Status', type: 'select', required: true, wide: true, options: options('ACTIVE', 'SUSPENDED', 'CLOSED').filter((s) => s.value !== dialog.status) }, { name: 'reason', label: 'Reason', type: 'textarea', required: true }]} submitLabel="Change status" danger done="Status changed" onClose={() => setDialog(null)} onSubmit={(p) => post(`/platform/companies/${dialog.id}/status`, p)} />}
      <Modal title="Share this link" open={!!link} onClose={() => setLink(null)}>{link && <InviteLink url={link} />}</Modal>
    </Card>
  )
}

function Audit() {
  const events = useGet<PlatformEvent[]>('/platform/audit?limit=100')
  const companies = useGet<PlatformCompany[]>('/platform/companies')
  return (
    <Card title="Latest platform events">
      <Loadable q={events}>
        <Table
          rows={events.data ?? []}
          rowKey={(e) => e.id}
          empty={<Empty icon={History} title="Nothing recorded yet">Platform actions are logged here as they happen.</Empty>}
          columns={[
            { key: 't', header: 'When', cell: (e) => dateTime(e.occurredAt) },
            { key: 'a', header: 'Event', cell: (e) => label(e.action) },
            { key: 'c', header: 'Company', cell: (e) => companies.data?.find((c) => c.id === e.companyId)?.displayName ?? '—' },
          ]}
        />
      </Loadable>
    </Card>
  )
}

function Encryption() {
  const status = useGet<DataKeyStatus>('/platform/data-key')
  const [open, setOpen] = useState(false)
  const k = status.data
  return (
    <Loadable q={status}>
      {k && (
        <Card title="Encryption key" action={k.pending > 0 && <button className="btn btn-primary" onClick={() => setOpen(true)}>Re-encrypt {k.pending}</button>}>
          <p className="mb-5 max-w-prose text-sm text-muted">Bank account numbers and tax IDs are encrypted with key <span className="font-mono text-ink">{k.currentKeyId}</span>. {k.pending ? `${k.pending} values still use an older key.` : 'Nothing uses an older key.'}</p>
          {k.unreadable > 0 && <p className="mb-5 text-sm text-bad">{k.unreadable} values use a key that is not configured and cannot be read.</p>}
          <Table rows={k.usage} rowKey={(u) => u.keyId} empty={<Empty icon={KeyRound} title="Nothing encrypted yet" />} columns={[{ key: 'k', header: 'Key', cell: (u) => <span className="font-mono">{u.keyId}</span> }, { key: 'b', header: 'Bank accounts', align: 'right', cell: (u) => u.bankAccounts }, { key: 't', header: 'Tax IDs', align: 'right', cell: (u) => u.taxIds }, { key: 'c', header: 'Use', cell: (u) => u.current ? 'Current' : u.configured ? 'Older' : 'Not configured' }]} />
          {open && <FormModal title="Re-encrypt with the current key?" intro={`Type ${k.currentKeyId} to confirm. Keep the older key configured until this has finished.`} fields={[{ name: 'confirmKeyId', label: 'Key name', required: true, wide: true }]} submitLabel="Re-encrypt" done="Re-encryption finished" onClose={() => setOpen(false)} onSubmit={async (p) => {
            const result = await post<{ failures: { displayName: string; error: string }[] }>('/platform/data-key/rotate', p)
            if (result.failures?.length) throw new ApiError(500, 'These companies could not be re-encrypted. All the others are done.', undefined, undefined, result.failures.map((f) => ({ field: f.displayName, message: f.error })))
          }} />}
        </Card>
      )}
    </Loadable>
  )
}

export function Platform() {
  const overview = useGet<PlatformOverview>('/platform/overview')
  const [tab, setTab] = useState<'companies' | 'audit' | 'encryption'>('companies')
  const o = overview.data
  return (
    <>
      <PageHeader title="Platform" subtitle="Companies on PayFlow. You cannot see their people or payroll from here." />
      <div className="mb-8"><Loadable q={overview}>{o && <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-4"><Stat label="Companies" value={o.companies} hint={`${o.createdLast30Days} added in 30 days`} /><Stat label="Active" value={o.byStatus.ACTIVE ?? 0} /><Stat label="Suspended" value={o.byStatus.SUSPENDED ?? 0} tone={o.byStatus.SUSPENDED ? 'warn' : undefined} /><Stat label="Members" value={o.members} /></div>}</Loadable></div>
      <Tabs tabs={[{ id: 'companies', label: 'Companies' }, { id: 'audit', label: 'Audit log' }, { id: 'encryption', label: 'Encryption' }]} value={tab} onChange={setTab} />
      {tab === 'companies' && <Companies />}
      {tab === 'audit' && <Audit />}
      {tab === 'encryption' && <Encryption />}
    </>
  )
}
