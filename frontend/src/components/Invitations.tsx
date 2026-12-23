import { useState } from 'react'
import { post } from '../lib/api'
import { useAct, useToast } from '../lib/act'
import { useAuth } from '../lib/auth'
import { dateTime, label } from '../lib/format'
import type { Invitation, IssuedInvitation } from '../lib/types'
import { Badge, Empty, Table } from './ui'
import { Send } from 'lucide-react'

export function InviteLink({ url }: { url: string }) {
  const toast = useToast()
  const [copied, setCopied] = useState(false)
  return (
    <div className="space-y-4">
      <p className="text-sm text-muted">PayFlow does not send email yet. Copy this link and send it to them yourself. It is shown only once, and anyone who has it can use it.</p>
      <input className="field font-mono text-xs" readOnly value={url} aria-label="Invitation link" onFocus={(e) => e.target.select()} />
      <button
        className="btn btn-primary"
        onClick={() =>
          navigator.clipboard.writeText(url).then(
            () => setCopied(true),
            () => toast('Could not copy. Select the link and copy it by hand.', true),
          )
        }
      >
        {copied ? 'Copied' : 'Copy link'}
      </button>
    </div>
  )
}

export function InvitationList({ rows, onLink }: { rows: Invitation[]; onLink: (url: string) => void }) {
  const { act, busy } = useAct()
  const all = useAuth().has('membership:manage')
  return (
    <Table
      rows={rows}
      rowKey={(i) => i.id}
      empty={<Empty icon={Send} title="No invitations waiting">Invite someone and they stay listed here until they accept.</Empty>}
      columns={[
        { key: 'who', header: 'Invited', cell: (i) => <>{i.fullName ?? i.email}{i.fullName && <span className="block text-xs text-muted">{i.email}</span>}</> },
        { key: 'for', header: 'For', cell: (i) => i.purpose === 'SELF_ONBOARDING' ? 'Self-onboarding' : i.roleCodes.map(label).join(', ') },
        { key: 'status', header: 'Status', cell: (i) => <Badge status={i.status} /> },
        { key: 'exp', header: 'Expires', cell: (i) => dateTime(i.expiresAt) },
        {
          key: 'act',
          header: '',
          align: 'right',
          cell: (i) => (all || i.roleCodes.every((r) => r === 'EMPLOYEE')) && (i.status === 'PENDING' || i.status === 'EXPIRED') && (
            <div className="flex justify-end gap-2">
              <button className="btn btn-ghost" disabled={busy} onClick={() => act(async () => onLink((await post<IssuedInvitation>(`/invitations/${i.id}/resend`)).inviteUrl))}>New link</button>
              {i.status === 'PENDING' && <button className="btn btn-danger" disabled={busy} onClick={() => act(() => post(`/invitations/${i.id}/revoke`), 'Invitation revoked')}>Revoke</button>}
            </div>
          ),
        },
      ]}
    />
  )
}
