import { useState, type FormEvent } from 'react'
import { Link, useNavigate } from 'react-router'
import { useAuth } from '../../lib/auth'
import { ApiError } from '../../lib/api'
import { ErrorNote, Input } from '../../components/ui'
import { AuthShell, PhotoAside } from './AuthShell'

export function Register() {
  const { register } = useAuth()
  const navigate = useNavigate()
  const [form, setForm] = useState({ fullName: '', email: '', password: '', companyName: '' })
  const [error, setError] = useState<unknown>(null)
  const [busy, setBusy] = useState(false)
  const set = (k: keyof typeof form) => (e: { target: { value: string } }) => setForm({ ...form, [k]: e.target.value })
  const fe = (f: string) => (error instanceof ApiError ? error.fieldError(f) : undefined)

  async function submit(e: FormEvent) {
    e.preventDefault()
    setBusy(true)
    setError(null)
    try {
      await register(form)
      navigate('/app/setup', { replace: true })
    } catch (err) {
      setError(err)
    } finally {
      setBusy(false)
    }
  }

  return (
    <AuthShell title="Set up payroll for your company" subtitle="You become the company admin. Invite HR, payroll and finance once you are in." footer={<>Already on PayFlow? <Link className="text-accent underline-offset-4 hover:underline" to="/login">Sign in</Link></>} aside={<PhotoAside photo={{ src: "/assets/img/onboarding/register.jpg", alt: "A team working together on laptops" }} eyebrow="Ready in about 10 minutes" title="From sign-up to your first payroll in six short steps" points={["Company details", "Payroll settings", "Departments", "People", "Roles", "Review"]} />}>
      <form className="space-y-4" onSubmit={submit} noValidate>
        <Input label="Your full name" autoComplete="name" required value={form.fullName} onChange={set('fullName')} error={fe('fullName')} />
        <Input label="Work email" type="email" autoComplete="email" required value={form.email} onChange={set('email')} error={fe('email')} />
        <Input label="Password" type="password" autoComplete="new-password" required value={form.password} onChange={set('password')} error={fe('password')} hint="At least 12 characters, not your email or a common password." />
        <Input label="Company name" autoComplete="organization" required value={form.companyName} onChange={set('companyName')} error={fe('companyName')} />
        <ErrorNote error={error} />
        <button className="btn btn-primary w-full" disabled={busy}>
          {busy ? 'Creating your company' : 'Create company'}
        </button>
      </form>
    </AuthShell>
  )
}
