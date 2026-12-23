import { lazy, Suspense, type ComponentType, type ReactNode } from 'react'
import { Navigate, Route, Routes, useLocation } from 'react-router'
import { useAuth } from './lib/auth'
import { AppLayout } from './components/AppLayout'
import { Empty, Loading } from './components/ui'
import { Login } from './pages/auth/Login'
import { Register } from './pages/auth/Register'
import { AcceptInvite } from './pages/auth/AcceptInvite'
import { Dashboard } from './pages/Dashboard'
import { Building2 } from 'lucide-react'

function page<M>(load: () => Promise<M>, pick: (module: M) => ComponentType) {
  return lazy(async () => ({ default: pick(await load()) }))
}

const MyAttendance = page(() => import('./pages/me/MyAttendance'), (m) => m.MyAttendance)
const MyLeave = page(() => import('./pages/me/MyLeave'), (m) => m.MyLeave)
const MyPayslips = page(() => import('./pages/me/MyPayslips'), (m) => m.MyPayslips)
const MyProfile = page(() => import('./pages/me/MyProfile'), (m) => m.MyProfile)
const Approvals = page(() => import('./pages/Approvals'), (m) => m.Approvals)
const Team = page(() => import('./pages/Team'), (m) => m.Team)
const People = page(() => import('./pages/people/People'), (m) => m.People)
const Person = page(() => import('./pages/people/Person'), (m) => m.Person)
const ImportPeople = page(() => import('./pages/people/ImportPeople'), (m) => m.ImportPeople)
const ImportReview = page(() => import('./pages/people/ImportPeople'), (m) => m.ImportReview)
const CompanyAttendance = page(() => import('./pages/CompanyAttendance'), (m) => m.CompanyAttendance)
const CompanyLeave = page(() => import('./pages/CompanyLeave'), (m) => m.CompanyLeave)
const Announcements = page(() => import('./pages/Announcements'), (m) => m.Announcements)
const Payroll = page(() => import('./pages/payroll/Payroll'), (m) => m.Payroll)
const PeriodPage = page(() => import('./pages/payroll/PeriodPage'), (m) => m.PeriodPage)
const Payments = page(() => import('./pages/payroll/Payments'), (m) => m.Payments)
const BatchPage = page(() => import('./pages/payroll/Payments'), (m) => m.BatchPage)
const Compensation = page(() => import('./pages/payroll/Compensation'), (m) => m.Compensation)
const Reports = page(() => import('./pages/Reports'), (m) => m.Reports)
const Settings = page(() => import('./pages/admin/Settings'), (m) => m.Settings)
const Organization = page(() => import('./pages/admin/Organization'), (m) => m.Organization)
const Setup = page(() => import('./pages/admin/Setup'), (m) => m.Setup)
const Platform = page(() => import('./pages/admin/Platform'), (m) => m.Platform)

function RequireAuth({ children }: { children: ReactNode }) {
  const { me, ready } = useAuth()
  const location = useLocation()
  if (!ready) return <div className="p-8"><Loading /></div>
  if (!me) return <Navigate to="/login" replace state={{ from: location.pathname }} />
  return <>{children}</>
}

function Home() {
  const { me, ready } = useAuth()
  if (!ready) return null
  return <Navigate to={me ? '/app' : '/login'} replace />
}

function Start() {
  const { me, has } = useAuth()
  const company = me?.activeCompany
  if (!company) return me?.platformAdmin ? <Navigate to="/app/platform" replace /> : <Empty icon={Building2} title="You do not belong to a company right now">Ask your company admin to invite you or restore your access.</Empty>
  if (has('company:update') && company.onboardingStatus !== 'COMPLETED') return <Navigate to="/app/setup" replace />
  if (!company.employeeId && has('self:profile')) return <Navigate to="/app/me/profile" replace />
  return <Dashboard />
}

function Show({ when, any, children }: { when?: boolean; any?: string[]; children: ReactNode }) {
  const { hasAny } = useAuth()
  if (when === false || (any && !hasAny(...any))) return <Empty tone="locked" title="You do not have access to this">Ask a company admin if you need it.</Empty>
  return <Suspense fallback={<Loading />}>{children}</Suspense>
}

export function App() {
  const { me } = useAuth()
  return (
    <Routes>
      <Route path="/" element={<Home />} />
      <Route path="/login" element={<Login />} />
      <Route path="/register" element={<Register />} />
      <Route path="/invite/:token" element={<AcceptInvite />} />
      <Route path="/app" element={<RequireAuth><AppLayout /></RequireAuth>}>
        <Route index element={<Start />} />
        <Route path="me/attendance" element={<Show any={['self:attendance']}><MyAttendance /></Show>} />
        <Route path="me/leave" element={<Show any={['self:leave']}><MyLeave /></Show>} />
        <Route path="me/payslips" element={<Show any={['self:payslip']}><MyPayslips /></Show>} />
        <Route path="me/profile" element={<Show any={['self:profile']}><MyProfile /></Show>} />
        <Route path="approvals" element={<Show any={['leave:decide', 'attendance_correction:decide']}><Approvals /></Show>} />
        <Route path="team" element={<Show any={['team:read']}><Team /></Show>} />
        <Route path="employees" element={<Show any={['employee:read', 'employee:manage', 'employee:read_basic']}><People /></Show>} />
        <Route path="employees/import" element={<Show any={['employee:import']}><ImportPeople /></Show>} />
        <Route path="employees/import/:batchId" element={<Show any={['employee:import']}><ImportReview /></Show>} />
        <Route path="employees/:id" element={<Show any={['employee:read', 'employee:manage', 'employee:read_basic']}><Person /></Show>} />
        <Route path="attendance" element={<Show any={['attendance:read']}><CompanyAttendance /></Show>} />
        <Route path="leave" element={<Show any={['leave:read', 'leave_policy:read', 'leave_policy:manage']}><CompanyLeave /></Show>} />
        <Route path="announcements" element={<Show when={!!me?.activeCompany}><Announcements /></Show>} />
        <Route path="payroll" element={<Show any={['payroll_period:read']}><Payroll /></Show>} />
        <Route path="payroll/:id" element={<Show any={['payroll_period:read']}><PeriodPage /></Show>} />
        <Route path="payments" element={<Show any={['payment:read']}><Payments /></Show>} />
        <Route path="payments/:id" element={<Show any={['payment:read']}><BatchPage /></Show>} />
        <Route path="compensation" element={<Show any={['salary:read', 'salary:manage']}><Compensation /></Show>} />
        <Route path="reports" element={<Show any={['report:admin', 'report:hr', 'report:payroll', 'report:finance', 'report:team']}><Reports /></Show>} />
        <Route path="settings" element={<Show any={['company:update', 'membership:read', 'payroll_settings:read']}><Settings /></Show>} />
        <Route path="setup" element={<Show any={['company:update']}><Setup /></Show>} />
        <Route path="organization" element={<Show any={['org:read', 'org:manage']}><Organization /></Show>} />
        <Route path="platform" element={<Show when={!!me?.platformAdmin}><Platform /></Show>} />
        <Route path="*" element={<Navigate to="/app" replace />} />
      </Route>
      <Route path="*" element={<Navigate to="/" replace />} />
    </Routes>
  )
}
