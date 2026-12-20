import type { ReactNode } from 'react'
import { Link } from 'react-router'
import { Logo } from '../../components/Logo'

const slip = [
  ['Basic', '50,000.00'],
  ['House rent allowance', '20,000.00'],
  ['Special allowance', '27,500.00'],
]
const deductions = [
  ['Provident fund', '1,800.00'],
  ['Professional tax', '200.00'],
]

function PayslipPreview() {
  return (
    <div className="card w-full max-w-md p-6 shadow-2xl shadow-black/50" aria-hidden>
      <div className="flex items-start justify-between">
        <div>
          <div className="text-xs uppercase tracking-wider text-muted">Payslip · December 2026</div>
          <div className="mt-1 font-display text-xl">Asha Menon</div>
          <div className="text-xs text-muted">EMP-0042 · Engineering</div>
        </div>
        <span className="rounded-sm border border-good/30 px-2 py-0.5 text-xs text-good">Paid</span>
      </div>
      <div className="mt-6 grid grid-cols-2 gap-6 text-sm">
        <div>
          <div className="mb-2 text-xs uppercase tracking-wider text-muted">Earnings</div>
          {slip.map(([k, v]) => (
            <div key={k} className="flex justify-between border-b border-line/60 py-1.5">
              <span className="text-muted">{k}</span>
              <span className="num">{v}</span>
            </div>
          ))}
        </div>
        <div>
          <div className="mb-2 text-xs uppercase tracking-wider text-muted">Deductions</div>
          {deductions.map(([k, v]) => (
            <div key={k} className="flex justify-between border-b border-line/60 py-1.5">
              <span className="text-muted">{k}</span>
              <span className="num">{v}</span>
            </div>
          ))}
        </div>
      </div>
      <div className="mt-6 flex items-end justify-between rounded-sm bg-raised px-4 py-3">
        <span className="text-sm text-muted">Net pay</span>
        <span className="num font-display text-2xl text-accent">₹95,500.00</span>
      </div>
      <div className="mt-3 text-xs text-muted">Rupees ninety-five thousand five hundred only</div>
    </div>
  )
}

export function AuthShell({ title, subtitle, children, footer }: { title: string; subtitle?: string; children: ReactNode; footer?: ReactNode }) {
  return (
    <div className="grid min-h-screen lg:grid-cols-2">
      <div className="flex flex-col px-6 py-8 sm:px-12">
        <Link to="/" className="w-fit">
          <Logo />
        </Link>
        <main className="mx-auto flex w-full max-w-sm flex-1 flex-col justify-center py-12">
          <h1 className="text-3xl">{title}</h1>
          {subtitle && <p className="mt-2 text-sm text-muted">{subtitle}</p>}
          <div className="mt-8">{children}</div>
          {footer && <div className="mt-8 text-sm text-muted">{footer}</div>}
        </main>
      </div>
      <div className="relative hidden items-center justify-center overflow-hidden border-l border-line bg-surface p-12 lg:flex">
        <div className="absolute inset-0 opacity-40 [background:radial-gradient(60%_50%_at_70%_30%,#a0867233,transparent)]" />
        <div className="relative">
          <PayslipPreview />
          <p className="mt-8 max-w-md text-sm text-muted">Attendance, leave and salary flow into one calculation. Approvers sign off, the bank file goes out, and every employee gets a payslip they can trust.</p>
        </div>
      </div>
    </div>
  )
}
