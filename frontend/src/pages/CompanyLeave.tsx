import { useState } from 'react'
import { del, post, put, query } from '../lib/api'
import { useAct } from '../lib/act'
import { useAuth } from '../lib/auth'
import { useGet } from '../lib/hooks'
import { date, label, monthEnd, number, thisMonth } from '../lib/format'
import type { LeavePolicy, LeaveRequest, LeaveType } from '../lib/types'
import { Badge, Card, Empty, Input, Loadable, Modal, PageHeader, Select, Table, Tabs } from '../components/ui'
import { FormModal, type FieldDef } from '../components/FormModal'
import { LeaveDates, LeaveName } from '../components/Leave'
import { CalendarRange, ScrollText } from 'lucide-react'

const accruals = [{ value: 'ANNUAL_UPFRONT', label: 'All at once each year' }, { value: 'MONTHLY', label: 'A share every month' }, { value: 'NONE', label: 'No entitlement' }]
const policyFields: FieldDef[] = [
  { name: 'effectiveFrom', label: 'Starts on', type: 'date', required: true },
  { name: 'accrual', label: 'How days are given', type: 'select', required: true, options: accruals },
  { name: 'entitlementDays', label: 'Days a year', type: 'decimal', show: (v) => v.accrual !== 'NONE' },
  { name: 'carryForwardMax', label: 'Most days carried over', type: 'decimal', show: (v) => v.accrual !== 'NONE' },
  { name: 'minServiceDays', label: 'Days of service needed first', type: 'int', min: 0, max: 3650 },
  { name: 'maxConsecutiveDays', label: 'Longest single request, in days', type: 'int', min: 1, max: 366 },
  { name: 'allowNegative', label: 'Allow requests beyond the balance', type: 'checkbox' },
]

function Requests() {
  const { has, me } = useAuth()
  const [filter, setFilter] = useState({ from: thisMonth() + '-01', to: monthEnd(thisMonth()), status: '' })
  const valid = !!filter.from && !!filter.to && filter.from <= filter.to
  const requests = useGet<LeaveRequest[]>(valid && '/leave-requests' + query(filter))
  const [cancelling, setCancelling] = useState<LeaveRequest | null>(null)
  return (
    <Card>
      <div className="mb-5 grid gap-4 sm:grid-cols-3">
        <Input label="From" type="date" value={filter.from} onChange={(e) => setFilter({ ...filter, from: e.target.value })} />
        <Input label="To" type="date" value={filter.to} error={valid ? undefined : 'Pick a range that ends after it starts'} onChange={(e) => setFilter({ ...filter, to: e.target.value })} />
        <Select label="Status" value={filter.status} onChange={(e) => setFilter({ ...filter, status: e.target.value })}><option value="">Any status</option>{['PENDING', 'APPROVED', 'REJECTED', 'CANCELLED'].map((s) => <option key={s} value={s}>{label(s)}</option>)}</Select>
      </div>
      <Loadable q={requests}>
        <Table
          rows={requests.data ?? []}
          rowKey={(r) => r.id}
          empty={<Empty icon={CalendarRange} title="No leave in this range">Nobody is off in these dates. Try a wider range.</Empty>}
          columns={[
            { key: 'who', header: 'Person', cell: (r) => r.employeeName },
            { key: 'type', header: 'Type', cell: (r) => <LeaveName name={r.leaveTypeName} color={r.color} /> },
            { key: 'dates', header: 'Dates', cell: (r) => <LeaveDates request={r} /> },
            { key: 'approver', header: 'Approver', cell: (r) => r.approverName ?? 'HR' },
            { key: 'status', header: 'Status', cell: (r) => <Badge status={r.status} /> },
            { key: 'act', header: '', align: 'right', cell: (r) => has('leave:admin') && r.status === 'APPROVED' && r.employeeId !== me?.activeCompany?.employeeId && <button className="btn btn-danger" onClick={() => setCancelling(r)}>Cancel leave</button> },
          ]}
        />
      </Loadable>
      {cancelling && <FormModal title="Cancel approved leave?" intro={`${cancelling.employeeName} gets ${number(cancelling.days, 1)} days back and the attendance entries are removed.`} fields={[{ name: 'reason', label: 'Reason', type: 'textarea', required: true }]} submitLabel="Cancel leave" danger done="Leave cancelled" onClose={() => setCancelling(null)} onSubmit={(p) => post(`/leave-requests/${cancelling.id}/admin-cancel`, { ...p, version: cancelling.version })} />}
    </Card>
  )
}

function Policies({ type, onClose }: { type: LeaveType; onClose: () => void }) {
  const manage = useAuth().has('leave_policy:manage')
  const { act, busy } = useAct()
  const policies = useGet<LeavePolicy[]>(`/leave-types/${type.id}/policies`)
  const [editing, setEditing] = useState<LeavePolicy | 'new' | null>(null)
  const draft = policies.data?.find((p) => p.status === 'DRAFT')
  return (
    <Modal title={`${type.name} policy`} open onClose={onClose} wide>
      <p className="mb-5 text-sm text-muted">An active policy cannot be edited. Draft a new version and activate it when it is ready.</p>
      <Loadable q={policies}>
        <Table
          rows={policies.data ?? []}
          rowKey={(p) => p.id}
          empty={<Empty icon={ScrollText} title="No policy yet">Without a policy this leave type gives no days. Add one to set the yearly entitlement.</Empty>}
          columns={[
            { key: 'v', header: 'Version', cell: (p) => <>{p.versionNo}<span className="block text-xs text-muted">from {date(p.effectiveFrom)}</span></> },
            { key: 'days', header: 'Days', cell: (p) => p.accrual === 'NONE' ? 'No entitlement' : <>{number(p.entitlementDays, 1)} a year<span className="block text-xs text-muted">{accruals.find((a) => a.value === p.accrual)?.label}</span></> },
            { key: 'carry', header: 'Carry over', cell: (p) => p.carryForwardMax ? `${number(p.carryForwardMax, 1)} days` : 'None' },
            { key: 'status', header: 'Status', cell: (p) => <Badge status={p.status} /> },
            {
              key: 'act',
              header: '',
              align: 'right',
              cell: (p) => manage && p.status === 'DRAFT' && (
                <div className="flex justify-end gap-2">
                  <button className="btn btn-danger" disabled={busy} onClick={() => act(() => del(`/leave-policies/${p.id}?version=${p.version}`), 'Draft discarded')}>Discard</button>
                  <button className="btn btn-ghost" onClick={() => setEditing(p)}>Edit</button>
                  <button className="btn btn-primary" disabled={busy} onClick={() => act(() => post(`/leave-policies/${p.id}/activate`, { version: p.version }), 'Policy activated')}>Activate</button>
                </div>
              ),
            },
          ]}
        />
      </Loadable>
      {manage && policies.data && !draft && <button className="btn btn-primary mt-5" onClick={() => setEditing('new')}>Draft a new version</button>}
      {editing && (
        <FormModal
          title={editing === 'new' ? 'New policy version' : `Edit version ${editing.versionNo}`}
          fields={policyFields}
          initial={editing === 'new' ? { minServiceDays: 0, accrual: 'ANNUAL_UPFRONT', ...type.currentPolicy, effectiveFrom: '' } : editing}
          done="Draft saved"
          onClose={() => setEditing(null)}
          onSubmit={(p) => editing === 'new' ? post(`/leave-types/${type.id}/policies`, p) : put(`/leave-policies/${editing.id}`, { ...p, version: editing.version })}
        />
      )}
    </Modal>
  )
}

function Types() {
  const manage = useAuth().has('leave_policy:manage')
  const { act, busy } = useAct()
  const types = useGet<LeaveType[]>('/leave-types?includeArchived=true')
  const [editing, setEditing] = useState<LeaveType | 'new' | null>(null)
  const [policyFor, setPolicyFor] = useState<LeaveType | null>(null)
  return (
    <Card title="Leave types" action={manage && <button className="btn btn-primary" onClick={() => setEditing('new')}>Add type</button>}>
      <Loadable q={types}>
        <Table
          rows={types.data ?? []}
          rowKey={(t) => t.id}
          columns={[
            { key: 'name', header: 'Type', cell: (t) => <><LeaveName name={t.name} color={t.color} /><span className="block text-xs text-muted">{t.code}</span></> },
            { key: 'paid', header: 'Pay', cell: (t) => t.paid ? 'Paid' : 'Unpaid' },
            { key: 'rules', header: 'Rules', cell: (t) => `${t.requiresApproval ? 'Needs approval' : 'Approved automatically'}${t.allowHalfDay ? ', half days allowed' : ''}` },
            { key: 'days', header: 'Days a year', align: 'right', cell: (t) => t.currentPolicy?.entitlementDays && t.currentPolicy.accrual !== 'NONE' ? number(t.currentPolicy.entitlementDays, 1) : '—' },
            { key: 'status', header: 'Status', cell: (t) => <Badge status={t.status} /> },
            {
              key: 'act',
              header: '',
              align: 'right',
              cell: (t) => (
                <div className="flex justify-end gap-2">
                  <button className="btn btn-ghost" onClick={() => setPolicyFor(t)}>Policy</button>
                  {manage && <button className="btn btn-ghost" onClick={() => setEditing(t)}>Edit</button>}
                  {manage && <button className="btn btn-ghost" disabled={busy} onClick={() => act(() => post(`/leave-types/${t.id}/${t.status === 'ACTIVE' ? 'archive' : 'restore'}`, { version: t.version }), t.status === 'ACTIVE' ? 'Type archived' : 'Type restored')}>{t.status === 'ACTIVE' ? 'Archive' : 'Restore'}</button>}
                </div>
              ),
            },
          ]}
        />
      </Loadable>
      {policyFor && <Policies type={policyFor} onClose={() => setPolicyFor(null)} />}
      {editing && (
        <FormModal
          title={editing === 'new' ? 'Add a leave type' : `Edit ${editing.name}`}
          fields={[
            { name: 'name', label: 'Name', required: true, maxLength: 60 },
            { name: 'code', label: 'Short code', required: true, maxLength: 10 },
            { name: 'color', label: 'Colour', type: 'color' },
            { name: 'paid', label: 'Paid leave', type: 'checkbox', hint: 'Cannot change once someone has requested it' },
            { name: 'requiresApproval', label: 'Needs approval', type: 'checkbox' },
            { name: 'allowHalfDay', label: 'Allow half days', type: 'checkbox' },
          ]}
          initial={editing === 'new' ? { paid: true, requiresApproval: true, allowHalfDay: true, color: '#a08672' } : { ...editing, color: editing.color || '#8f8f8f' }}
          done="Leave type saved"
          onClose={() => setEditing(null)}
          onSubmit={(p) => editing === 'new' ? post('/leave-types', p) : put(`/leave-types/${editing.id}`, { ...p, version: editing.version })}
        />
      )}
    </Card>
  )
}

export function CompanyLeave() {
  const { has, hasAny } = useAuth()
  const tabs = [...(has('leave:read') ? [{ id: 'requests' as const, label: 'Requests' }] : []), ...(hasAny('leave_policy:read', 'leave_policy:manage') ? [{ id: 'types' as const, label: 'Types and policies' }] : [])]
  const [tab, setTab] = useState<'requests' | 'types'>(tabs[0]?.id ?? 'requests')
  return (
    <>
      <PageHeader title="Leave" subtitle="Company leave and the rules behind it." />
      <Tabs tabs={tabs} value={tab} onChange={setTab} />
      {tab === 'requests' ? <Requests /> : <Types />}
    </>
  )
}
