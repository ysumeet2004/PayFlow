import { useState, type FormEvent } from 'react'
import { Link, useLocation, useNavigate } from 'react-router'
import { useAuth } from '../../lib/auth'
import { ApiError } from '../../lib/api'
import { ErrorNote, Input } from '../../components/ui'
import { AuthShell } from './AuthShell'

export function Login() {
  const { login } = useAuth()
  const navigate = useNavigate()
  const location = useLocation()
  const [email, setEmail] = useState('')
  const [password, setPassword] = useState('')
  const [error, setError] = useState<unknown>(null)
  const [busy, setBusy] = useState(false)

  async function submit(e: FormEvent) {
    e.preventDefault()
    setBusy(true)
    setError(null)
    try {
      const me = await login(email, password)
      const from = (location.state as { from?: string } | null)?.from
      navigate(from ?? (me.activeCompany ? '/app' : me.platformAdmin ? '/app/platform' : '/app'), { replace: true })
    } catch (err) {
      setError(err)
    } finally {
      setBusy(false)
    }
  }

  return (
    <AuthShell title="Sign in to PayFlow" subtitle="Use the email your company invited you with." footer={<>New company? <Link className="text-accent underline-offset-4 hover:underline" to="/register">Create an account</Link></>}>
      <form className="space-y-4" onSubmit={submit} noValidate>
        <Input label="Work email" type="email" autoComplete="email" required value={email} onChange={(e) => setEmail(e.target.value)} error={error instanceof ApiError ? error.fieldError('email') : undefined} />
        <Input label="Password" type="password" autoComplete="current-password" required value={password} onChange={(e) => setPassword(e.target.value)} />
        <ErrorNote error={error} />
        <button className="btn btn-primary w-full" disabled={busy || !email || !password}>
          {busy ? 'Signing in' : 'Sign in'}
        </button>
      </form>
    </AuthShell>
  )
}
