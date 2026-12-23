import { useEffect, useState, type FormEvent } from 'react'
import { Link, useNavigate, useParams } from 'react-router'
import { useAuth } from '../../lib/auth'
import { ApiError, post } from '../../lib/api'
import { ErrorNote, Input, Loading } from '../../components/ui'
import { AuthShell, PhotoAside } from './AuthShell'

type Preview = { companyName: string; email: string; fullName?: string; roleCodes: string[]; status: string; accountExists?: boolean }

export function AcceptInvite() {
  const { token = '' } = useParams()
  const { me, acceptInvite, logout } = useAuth()
  const navigate = useNavigate()
  const [preview, setPreview] = useState<Preview | null>(null)
  const [loadError, setLoadError] = useState<unknown>(null)
  const [fullName, setFullName] = useState('')
  const [password, setPassword] = useState('')
  const [error, setError] = useState<unknown>(null)
  const [busy, setBusy] = useState(false)

  useEffect(() => {
    post<Preview>('/invitations/lookup', { token })
      .then((p) => {
        setPreview(p)
        setFullName(p.fullName ?? '')
      })
      .catch(setLoadError)
  }, [token])

  async function submit(e: FormEvent) {
    e.preventDefault()
    setBusy(true)
    setError(null)
    try {
      await acceptInvite(preview?.accountExists ? { token } : { token, fullName, password })
      navigate('/app', { replace: true })
    } catch (err) {
      setError(err)
    } finally {
      setBusy(false)
    }
  }

  if (loadError || (preview && preview.status !== 'PENDING')) {
    return (
      <AuthShell title="This invitation cannot be used" subtitle="It may have expired, been revoked or already been used. Ask whoever invited you to send a new link.">
        <Link className="btn btn-ghost" to="/login">Go to sign in</Link>
      </AuthShell>
    )
  }
  if (!preview) return <AuthShell title="Opening your invitation"><Loading /></AuthShell>

  const needsLogin = preview.accountExists && (!me || me.email.toLowerCase() !== preview.email.toLowerCase())
  if (me && me.email.toLowerCase() !== preview.email.toLowerCase()) {
    return (
      <AuthShell title={`Join ${preview.companyName}`} subtitle={`This invitation is for ${preview.email}, but you are signed in as ${me.email}.`}>
        <ErrorNote error={error} />
        <button className="btn btn-primary w-full" onClick={() => logout().catch(setError)}>Sign out to continue</button>
      </AuthShell>
    )
  }
  return (
    <AuthShell title={`Join ${preview.companyName}`} subtitle={`Invitation for ${preview.email}`} aside={<PhotoAside photo={{ src: "/assets/img/onboarding/invite.jpg", alt: "A team gathered in a bright office" }} eyebrow="You are invited" title={`${preview.companyName} runs payroll on PayFlow`} points={["See your payslips", "Request leave", "Fix attendance", "Keep bank details current"]} />}>
      {needsLogin ? (
        <div className="space-y-4">
          <p className="text-sm text-muted">You already have a PayFlow account. Sign in with {preview.email}, then open this link again to accept.</p>
          <Link className="btn btn-primary w-full" to="/login" state={{ from: `/invite/${token}` }}>Sign in to accept</Link>
        </div>
      ) : (
        <form className="space-y-4" onSubmit={submit} noValidate>
          {!preview.accountExists && (
            <>
              <Input label="Your full name" autoComplete="name" value={fullName} onChange={(e) => setFullName(e.target.value)} error={error instanceof ApiError ? error.fieldError('fullName') : undefined} />
              <Input label="Choose a password" type="password" autoComplete="new-password" value={password} onChange={(e) => setPassword(e.target.value)} error={error instanceof ApiError ? error.fieldError('password') : undefined} hint="At least 12 characters." />
            </>
          )}
          <ErrorNote error={error} />
          <button className="btn btn-primary w-full" disabled={busy}>{busy ? 'Joining' : 'Accept invitation'}</button>
        </form>
      )}
    </AuthShell>
  )
}
