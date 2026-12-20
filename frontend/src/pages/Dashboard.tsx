import { Link } from 'react-router'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { ArrowRight } from 'lucide-react'
import { get, post } from '../lib/api'
import { useDownload } from '../lib/act'
import { useAuth } from '../lib/auth'
import { date, label, money, number, time } from '../lib/format'
import { Badge, Card, ErrorNote, Loading, PageHeader, Stat } from '../components/ui'

type SelfDash = {
  firstName?: string
  today?: { date: string; status?: string; clockInAt?: string; clockOutAt?: string }
  leave: { code: string; name: string; color?: string; available: string }[]
  payslip?: { id: string; period: string; paymentDate: string; netPay: string; currency: string }
  pendingLeaveRequests: number
  pendingCorrections: number
  unreadNotifications: number
  unreadAnnouncements: number
}

type CompanyDash = {
  date: string
  team?: { size: number; onLeaveToday: number; pendingLeaveApprovals: number; pendingCorrections: number }
  people?: { active: number; onNotice: number; pendingReview: number; joinersThisMonth: number; leaversThisMonth: number; upcomingJoiners: number; byDepartment: { department: string; count: number }[] }
  leave?: { pendingWithHr: number; onLeaveToday: number }
  payroll?: { periodCode?: string; periodStatus?: string; paymentDate?: string; runStatus?: string; employees?: number; totalGross?: string; totalNet?: string; currency?: string; blockingExceptions: number; openWarnings: number; pendingInputs: number }
  finance?: { runsAwaitingApproval: number; openBatches: number; failedPayments: number; lastFinalizedPeriod?: string; lastNetPay?: string; lastEmployerCost?: string; currency?: string }
  admin?: { activeMembers: number; pendingInvitations: number; departments: number; locations: number }
}

function greeting() {
  const h = new Date().getHours()
  return h < 12 ? 'Good morning' : h < 17 ? 'Good afternoon' : 'Good evening'
}

function TodayCard({ today }: { today: NonNullable<SelfDash['today']> }) {
  const qc = useQueryClient()
  const act = useMutation({
    mutationFn: (kind: 'check-in' | 'check-out') => post(`/me/attendance/${kind}`),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['dashboard'] }),
  })
  const checkedIn = !!today.clockInAt
  const checkedOut = !!today.clockOutAt
  return (
    <Card title="Today" action={today.status && <Badge status={today.status} />}>
      <div className="grid grid-cols-2 gap-4 text-sm">
        <div>
          <div className="text-xs text-muted">Checked in</div>
          <div className="num mt-1 font-display text-2xl">{time(today.clockInAt)}</div>
        </div>
        <div>
          <div className="text-xs text-muted">Checked out</div>
          <div className="num mt-1 font-display text-2xl">{time(today.clockOutAt)}</div>
        </div>
      </div>
      <div className="mt-5 flex gap-2">
        {!checkedIn && <button className="btn btn-primary" onClick={() => act.mutate('check-in')} disabled={act.isPending}>Check in</button>}
        {checkedIn && !checkedOut && <button className="btn btn-primary" onClick={() => act.mutate('check-out')} disabled={act.isPending}>Check out</button>}
        {checkedOut && <span className="text-sm text-muted">Day recorded. See you tomorrow.</span>}
      </div>
      {act.error && <div className="mt-3"><ErrorNote error={act.error} /></div>}
    </Card>
  )
}

export function Dashboard() {
  const { me, has } = useAuth()
  const { busy, download } = useDownload()
  const self = useQuery({ queryKey: ['dashboard', 'self'], queryFn: () => get<SelfDash>('/me/dashboard') })
  const company = useQuery({ queryKey: ['dashboard', 'company'], queryFn: () => get<CompanyDash>('/dashboard') })
  if (self.isLoading || company.isLoading) return <Loading />
  const s = self.data
  const c = company.data
  const name = s?.firstName ?? me?.fullName.split(' ')[0]

  return (
    <div className="space-y-10">
      <PageHeader title={`${greeting()}, ${name}`} subtitle={`${me?.activeCompany?.displayName} · ${date(c?.date)}`} />
      {(self.error || company.error) && <ErrorNote error={self.error ?? company.error} />}

      {s?.today && (
        <div className="grid gap-4 lg:grid-cols-3">
          {has('self:attendance') && <TodayCard today={s.today} />}
          {s.payslip ? (
            <Card title="Latest payslip" action={<Badge status="PUBLISHED">{s.payslip.period}</Badge>}>
              <div className="text-xs text-muted">Net pay · pay date {date(s.payslip.paymentDate)}</div>
              <div className="num mt-1 font-display text-3xl text-accent">{money(s.payslip.netPay, s.payslip.currency)}</div>
              <button className="btn btn-ghost mt-5" disabled={busy} onClick={() => download(`/me/payslips/${s.payslip!.id}/download`)}>Download PDF</button>
            </Card>
          ) : (
            <Card title="Latest payslip">
              <p className="text-sm text-muted">Your first payslip appears here once payroll for your first month is published.</p>
            </Card>
          )}
          <Card title="Leave balance" action={<Link className="text-sm text-accent hover:underline" to="/app/me/leave">Request leave</Link>}>
            <ul className="space-y-2">
              {s.leave.map((b) => (
                <li key={b.code} className="flex items-center justify-between text-sm">
                  <span className="flex items-center gap-2"><span className="h-2 w-2 rounded-full" style={{ background: b.color ?? '#8f8f8f' }} aria-hidden />{b.name}</span>
                  <span className="num">{number(b.available, 1)} days</span>
                </li>
              ))}
            </ul>
            {(s.pendingLeaveRequests > 0 || s.pendingCorrections > 0) && (
              <p className="mt-4 text-xs text-muted">{s.pendingLeaveRequests} leave request(s) and {s.pendingCorrections} correction(s) waiting for approval.</p>
            )}
          </Card>
        </div>
      )}

      {c?.team && (
        <section aria-labelledby="team-h">
          <h2 id="team-h" className="mb-4 text-xl">Your team</h2>
          <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
            <Stat label="People" value={c.team.size} />
            <Stat label="On leave today" value={c.team.onLeaveToday} />
            <Stat label="Leave to approve" value={c.team.pendingLeaveApprovals} tone={c.team.pendingLeaveApprovals ? 'warn' : undefined} hint={<Link className="text-accent hover:underline" to="/app/approvals">Open approvals</Link>} />
            <Stat label="Corrections to approve" value={c.team.pendingCorrections} tone={c.team.pendingCorrections ? 'warn' : undefined} />
          </div>
        </section>
      )}

      {c?.payroll && (
        <section aria-labelledby="pay-h">
          <div className="mb-4 flex items-center justify-between">
            <h2 id="pay-h" className="text-xl">Payroll {c.payroll.periodCode && <span className="text-muted">· {c.payroll.periodCode}</span>}</h2>
            <Link to="/app/payroll" className="inline-flex items-center gap-1 text-sm text-accent hover:underline">Open payroll <ArrowRight className="h-4 w-4" /></Link>
          </div>
          {c.payroll.periodCode ? (
            <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
              <Stat label="Period" value={label(c.payroll.periodStatus)} hint={`Pay date ${date(c.payroll.paymentDate)}`} />
              <Stat label="Run" value={c.payroll.runStatus ? label(c.payroll.runStatus) : 'Not started'} hint={c.payroll.employees != null ? `${c.payroll.employees} employees` : undefined} />
              <Stat label="Net pay" value={money(c.payroll.totalNet, c.payroll.currency ?? 'INR')} hint={c.payroll.totalGross ? `Gross ${money(c.payroll.totalGross, c.payroll.currency ?? 'INR')}` : undefined} />
              <Stat label="Exceptions" value={c.payroll.blockingExceptions + c.payroll.openWarnings} tone={c.payroll.blockingExceptions ? 'bad' : c.payroll.openWarnings ? 'warn' : 'good'} hint={`${c.payroll.blockingExceptions} blocking · ${c.payroll.pendingInputs} inputs pending`} />
            </div>
          ) : (
            <Card><p className="text-sm text-muted">No payroll period yet. Create the first month once payroll settings are active.</p></Card>
          )}
        </section>
      )}

      {c?.finance && (
        <section aria-labelledby="fin-h">
          <h2 id="fin-h" className="mb-4 text-xl">Finance</h2>
          <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
            <Stat label="Runs awaiting approval" value={c.finance.runsAwaitingApproval} tone={c.finance.runsAwaitingApproval ? 'warn' : undefined} />
            <Stat label="Open payment batches" value={c.finance.openBatches} />
            <Stat label="Failed payments" value={c.finance.failedPayments} tone={c.finance.failedPayments ? 'bad' : 'good'} />
            <Stat label="Last payroll cost" value={money(c.finance.lastEmployerCost, c.finance.currency ?? 'INR')} hint={c.finance.lastFinalizedPeriod ? `${c.finance.lastFinalizedPeriod} · net ${money(c.finance.lastNetPay, c.finance.currency ?? 'INR')}` : 'No finalized payroll yet'} />
          </div>
        </section>
      )}

      {c?.people && (
        <section aria-labelledby="ppl-h" className="grid gap-4 lg:grid-cols-3">
          <div className="lg:col-span-2">
            <h2 id="ppl-h" className="mb-4 text-xl">People</h2>
            <div className="grid gap-4 sm:grid-cols-3">
              <Stat label="Active" value={c.people.active} hint={`${c.people.onNotice} on notice`} />
              <Stat label="Joined this month" value={c.people.joinersThisMonth} hint={`${c.people.upcomingJoiners} starting soon`} />
              <Stat label="Waiting for review" value={c.people.pendingReview} tone={c.people.pendingReview ? 'warn' : undefined} hint={`${c.people.leaversThisMonth} leaving this month`} />
            </div>
          </div>
          <Card title="By department">
            <ul className="space-y-3">
              {c.people.byDepartment.map((d) => {
                const max = Math.max(...c.people!.byDepartment.map((x) => x.count), 1)
                return (
                  <li key={d.department} className="text-sm">
                    <div className="flex justify-between"><span>{d.department}</span><span className="num text-muted">{d.count}</span></div>
                    <div className="mt-1 h-1.5 rounded-full bg-raised"><div className="h-1.5 rounded-full bg-accent" style={{ width: `${(d.count / max) * 100}%` }} /></div>
                  </li>
                )
              })}
              {c.people.byDepartment.length === 0 && <li className="text-sm text-muted">No active employees yet.</li>}
            </ul>
          </Card>
        </section>
      )}

      {(c?.leave || c?.admin) && (
        <section aria-label="Administration" className="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
          {c.leave && <Stat label="Leave waiting for HR" value={c.leave.pendingWithHr} tone={c.leave.pendingWithHr ? 'warn' : undefined} />}
          {c.leave && <Stat label="On leave today" value={c.leave.onLeaveToday} />}
          {c.admin && <Stat label="Members" value={c.admin.activeMembers} hint={`${c.admin.pendingInvitations} invitations pending`} />}
          {c.admin && <Stat label="Departments" value={c.admin.departments} hint={`${c.admin.locations} locations`} />}
        </section>
      )}
    </div>
  )
}
