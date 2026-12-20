import { useState } from 'react'
import { post, put } from '../../lib/api'
import { useAct } from '../../lib/act'
import { useAuth } from '../../lib/auth'
import { useEmployeeOptions, useGet } from '../../lib/hooks'
import { dateTime, label, roleNames } from '../../lib/format'
import type { Invitation, IssuedInvitation, Membership } from '../../lib/types'
import { Badge, Card, Loadable, Modal, Table } from '../../components/ui'
import { FormModal } from '../../components/FormModal'
import { InvitationList, InviteLink } from '../../components/Invitations'

const roleOptions = Object.entries(roleNames).map(([value, name]) => ({ value, label: name }))

export function Members() {
  const { has, me, reload } = useAuth()
  const manage = has('membership:manage')
  const { act, busy } = useAct()
  const members = useGet<Membership[]>('/memberships')
  const invitations = useGet<Invitation[]>(manage && '/invitations?status=PENDING')
  const people = useEmployeeOptions(manage)
  const [dialog, setDialog] = useState<'invite' | { kind: 'roles' | 'link'; member: Membership } | null>(null)
  const [link, setLink] = useState<string | null>(null)
  const taken = new Set(members.data?.map((m) => m.employeeId))
  const one = dialog && typeof dialog === 'object' ? dialog : null
  const refreshSelf = async (member: Membership) => {
    if (member.userId === me?.userId) await reload()
  }
  return (
    <div className="space-y-6">
      <Card title="Members" action={manage && <button className="btn btn-primary" onClick={() => setDialog('invite')}>Invite someone</button>}>
        <Loadable q={members}>
          <Table
            rows={members.data ?? []}
            rowKey={(m) => m.id}
            columns={[
              { key: 'n', header: 'Name', cell: (m) => <>{m.fullName}<span className="block text-xs text-muted">{m.email}</span></> },
              { key: 'r', header: 'Roles', cell: (m) => m.roles.map((r) => roleNames[r] ?? label(r)).join(', ') || '—' },
              { key: 'e', header: 'Employee record', cell: (m) => m.employeeName ? `${m.employeeName} (${m.employeeCode})` : <span className="text-muted">Not linked</span> },
              { key: 'l', header: 'Last sign-in', cell: (m) => dateTime(m.lastLoginAt) },
              { key: 's', header: 'Status', cell: (m) => <Badge status={m.status} /> },
              {
                key: 'act',
                header: '',
                align: 'right',
                cell: (m) => manage && m.status !== 'REMOVED' && (
                  <div className="flex justify-end gap-2">
                    <button className="btn btn-ghost" onClick={() => setDialog({ kind: 'roles', member: m })}>Roles</button>
                    <button className="btn btn-ghost" onClick={() => setDialog({ kind: 'link', member: m })}>Link</button>
                    {m.userId !== me?.userId && (m.status === 'ACTIVE' ? <button className="btn btn-danger" disabled={busy} onClick={() => act(() => post(`/memberships/${m.id}/suspend`, { version: m.version }), 'Access suspended')}>Suspend</button> : <button className="btn btn-ghost" disabled={busy} onClick={() => act(() => post(`/memberships/${m.id}/reactivate`, { version: m.version }), 'Access restored')}>Restore</button>)}
                  </div>
                ),
              },
            ]}
          />
        </Loadable>
      </Card>
      {manage && <Card title="Invitations waiting"><Loadable q={invitations}><InvitationList rows={invitations.data ?? []} onLink={setLink} /></Loadable></Card>}
      {dialog === 'invite' && (
        <FormModal
          title="Invite someone"
          fields={[
            { name: 'email', label: 'Work email', type: 'email', required: true },
            { name: 'fullName', label: 'Full name', maxLength: 120 },
            { name: 'roleCodes', label: 'Roles', type: 'checks', options: roleOptions },
            { name: 'employeeId', label: 'Employee record', type: 'select', options: people.filter((p) => !taken.has(p.value)), wide: true, hint: 'Needed for the Employee and Manager roles' },
          ]}
          submitLabel="Create invitation"
          onClose={() => setDialog(null)}
          onSubmit={async (p) => setLink((await post<IssuedInvitation>('/invitations', { ...p, purpose: 'MEMBER' })).inviteUrl)}
        />
      )}
      {one?.kind === 'roles' && (
        <FormModal
          title={`Roles for ${one.member.fullName}`}
          intro={one.member.employeeId ? undefined : 'Employee and Manager need a linked employee record first.'}
          fields={[{ name: 'roleCodes', label: 'Roles', type: 'checks', options: roleOptions }]}
          initial={{ roleCodes: one.member.roles }}
          done="Roles saved"
          onClose={() => setDialog(null)}
          onSubmit={async (p) => { await put(`/memberships/${one.member.id}/roles`, { ...p, version: one.member.version }); await refreshSelf(one.member) }}
        />
      )}
      {one?.kind === 'link' && (
        <FormModal
          title={`Employee record for ${one.member.fullName}`}
          fields={[{ name: 'employeeId', label: 'Employee record', type: 'select', wide: true, options: people.filter((p) => p.value === one.member.employeeId || !taken.has(p.value)) }]}
          initial={one.member}
          done="Link saved"
          onClose={() => setDialog(null)}
          onSubmit={async (p) => { await put(`/memberships/${one.member.id}/employee`, { ...p, version: one.member.version }); await refreshSelf(one.member) }}
        />
      )}
      <Modal title="Share this link" open={!!link} onClose={() => setLink(null)}>{link && <InviteLink url={link} />}</Modal>
    </div>
  )
}
