import { CalendarCheck, CalendarDays, Coins, FileBarChart, FileText, Gauge, Building2, Landmark, Megaphone, Network, ShieldCheck, Users, UserRound, Wallet, Settings, Inbox } from 'lucide-react'
import type { Me } from './api'

export type NavItem = { to: string; label: string; icon: typeof Gauge; show: (me: Me, has: (p: string) => boolean) => boolean }
export type NavGroup = { title: string; items: NavItem[] }

const any = (has: (p: string) => boolean, ...ps: string[]) => ps.some(has)

export const navigation: NavGroup[] = [
  {
    title: 'Overview',
    items: [{ to: '/app', label: 'Dashboard', icon: Gauge, show: (me) => !!me.activeCompany }],
  },
  {
    title: 'My work',
    items: [
      { to: '/app/me/attendance', label: 'Attendance', icon: CalendarCheck, show: (_m, has) => has('self:attendance') },
      { to: '/app/me/leave', label: 'Leave', icon: CalendarDays, show: (_m, has) => has('self:leave') },
      { to: '/app/me/payslips', label: 'Payslips', icon: FileText, show: (_m, has) => has('self:payslip') },
      { to: '/app/me/profile', label: 'Profile', icon: UserRound, show: (_m, has) => has('self:profile') },
    ],
  },
  {
    title: 'Team',
    items: [
      { to: '/app/approvals', label: 'Approvals', icon: Inbox, show: (_m, has) => any(has, 'leave:decide', 'attendance_correction:decide', 'leave:admin') },
      { to: '/app/team', label: 'My team', icon: Network, show: (_m, has) => has('team:read') },
    ],
  },
  {
    title: 'Company',
    items: [
      { to: '/app/employees', label: 'People', icon: Users, show: (_m, has) => any(has, 'employee:read', 'employee:read_basic') },
      { to: '/app/attendance', label: 'Attendance', icon: CalendarCheck, show: (_m, has) => has('attendance:read') },
      { to: '/app/leave', label: 'Leave', icon: CalendarDays, show: (_m, has) => any(has, 'leave:admin', 'leave_policy:read') },
      { to: '/app/announcements', label: 'Announcements', icon: Megaphone, show: (me) => !!me.activeCompany },
    ],
  },
  {
    title: 'Money',
    items: [
      { to: '/app/payroll', label: 'Payroll', icon: Coins, show: (_m, has) => has('payroll_run:read') },
      { to: '/app/payments', label: 'Payments', icon: Wallet, show: (_m, has) => has('payment:read') },
      { to: '/app/compensation', label: 'Compensation', icon: Landmark, show: (_m, has) => has('salary:read') },
      { to: '/app/reports', label: 'Reports', icon: FileBarChart, show: (_m, has) => any(has, 'report:admin', 'report:hr', 'report:payroll', 'report:finance', 'report:team') },
    ],
  },
  {
    title: 'Admin',
    items: [
      { to: '/app/settings', label: 'Company settings', icon: Settings, show: (_m, has) => any(has, 'company:update', 'membership:read', 'payroll_settings:read') },
      { to: '/app/organization', label: 'Organization', icon: Building2, show: (_m, has) => has('org:read') },
      { to: '/app/platform', label: 'Platform', icon: ShieldCheck, show: (me) => me.platformAdmin },
    ],
  },
]
