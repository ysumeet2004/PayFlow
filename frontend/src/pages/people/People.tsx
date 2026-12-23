import { useDeferredValue, useState } from 'react'
import { Link, useNavigate } from 'react-router'
import { post, query } from '../../lib/api'
import { useAuth } from '../../lib/auth'
import { useGet, useOrgOptions, usePage } from '../../lib/hooks'
import { date, label } from '../../lib/format'
import type { Employee, Invitation, IssuedInvitation } from '../../lib/types'
import { Badge, Card, Empty, Loadable, Modal, PageHeader, Select, Table, Tabs } from '../../components/ui'
import { FormModal } from '../../components/FormModal'
import { InviteLink, InvitationList } from '../../components/Invitations'
import { Pager } from '../../components/Pager'
import { EmployeeForm } from './EmployeeForm'

const statuses = ['PENDING_REVIEW', 'ACTIVE', 'ON_LEAVE', 'NOTICE_PERIOD', 'TERMINATED']

export function People() {
  const { has, hasAny } = useAuth()
  const navigate = useNavigate()
  const full = hasAny('employee:read', 'employee:manage')
  const canInvite = hasAny('invitation:employee', 'membership:manage')
  const [tab, setTab] = useState<'people' | 'invitations'>('people')
  const [search, setSearch] = useState('')
  const q = useDeferredValue(search.trim())
  const [filter, setFilter] = useState({ status: '', departmentId: '' })
  const [page, setPage] = useState(0)
  const [dialog, setDialog] = useState<'add' | 'invite' | null>(null)
  const [link, setLink] = useState<string | null>(null)
  const org = useOrgOptions()
  const people = usePage<Employee>('/employees' + query({ q, ...filter, page, size: 20 }))
  const invitations = useGet<Invitation[]>(canInvite && '/invitations?status=PENDING')

  return (
    <>
      <PageHeader
        title="People"
        subtitle={people.data?.meta ? `${people.data.meta.totalElements} on record` : undefined}
        actions={
          <>
            {has('employee:import') && <Link className="btn btn-ghost" to="/app/employees/import">Import</Link>}
            {canInvite && <button className="btn btn-ghost" onClick={() => setDialog('invite')}>Invite to self-onboard</button>}
            {has('employee:manage') && <button className="btn btn-primary" onClick={() => setDialog('add')}>Add person</button>}
          </>
        }
      />
      {canInvite && <Tabs tabs={[{ id: 'people', label: 'People' }, { id: 'invitations', label: 'Invitations', count: invitations.data?.length }]} value={tab} onChange={setTab} />}
      {tab === 'invitations' ? (
        <Card><Loadable q={invitations}><InvitationList rows={invitations.data ?? []} onLink={setLink} /></Loadable></Card>
      ) : (
        <Card>
          <div className="mb-5 grid gap-4 sm:grid-cols-3">
            <div className="space-y-1.5">
              <label htmlFor="people-search" className="block text-sm">Search</label>
              <input id="people-search" type="search" className="field" placeholder="Name, code or email" value={search} onChange={(e) => { setSearch(e.target.value); setPage(0) }} />
            </div>
            <Select label="Status" value={filter.status} onChange={(e) => { setFilter({ ...filter, status: e.target.value }); setPage(0) }}>
              <option value="">Any status</option>
              {statuses.map((s) => <option key={s} value={s}>{label(s)}</option>)}
            </Select>
            {org.departments.length > 0 && (
              <Select label="Department" value={filter.departmentId} onChange={(e) => { setFilter({ ...filter, departmentId: e.target.value }); setPage(0) }}>
                <option value="">Any department</option>
                {org.departments.map((d) => <option key={d.value} value={d.value}>{d.label}</option>)}
              </Select>
            )}
          </div>
          <Loadable q={people}>
            <Table
              rows={people.data?.items ?? []}
              rowKey={(e) => e.id}
              onRow={(e) => navigate('/app/employees/' + e.id)}
              empty={<Empty tone="search" title="Nobody matches">Try a different search or filter.</Empty>}
              columns={[
                { key: 'name', header: 'Name', cell: (e) => <>{e.fullName}<span className="block text-xs text-muted">{e.employeeCode}</span></> },
                { key: 'role', header: 'Designation', cell: (e) => e.designation?.name ?? '—' },
                { key: 'dept', header: 'Department', cell: (e) => e.department?.name ?? '—' },
                ...(full ? [{ key: 'mgr', header: 'Reports to', cell: (e: Employee) => e.reportingManager?.name ?? '—' }, { key: 'hire', header: 'Joined', cell: (e: Employee) => date(e.hireDate) }] : []),
                { key: 'status', header: 'Status', cell: (e) => <Badge status={e.employmentStatus} /> },
              ]}
            />
            <Pager meta={people.data?.meta} onPage={setPage} />
          </Loadable>
        </Card>
      )}
      {dialog === 'add' && <EmployeeForm onClose={() => setDialog(null)} onSaved={(e) => navigate('/app/employees/' + e.id)} />}
      {dialog === 'invite' && (
        <FormModal
          title="Invite someone to self-onboard"
          intro="They fill in their own details, then you review and approve them."
          fields={[{ name: 'email', label: 'Work email', type: 'email', required: true, wide: true }, { name: 'fullName', label: 'Full name', wide: true, maxLength: 120 }]}
          submitLabel="Create invitation"
          onClose={() => setDialog(null)}
          onSubmit={async (p) => setLink((await post<IssuedInvitation>('/invitations', { ...p, purpose: 'SELF_ONBOARDING', roleCodes: ['EMPLOYEE'] })).inviteUrl)}
        />
      )}
      <Modal title="Share this link" open={!!link} onClose={() => setLink(null)}>{link && <InviteLink url={link} />}</Modal>
    </>
  )
}
