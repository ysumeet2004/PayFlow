import { useEffect, useState } from 'react'
import { NavLink, Outlet, useLocation, useNavigate } from 'react-router'
import { Bell, LogOut, Menu, X } from 'lucide-react'
import clsx from 'clsx'
import { useQuery } from '@tanstack/react-query'
import { roleNames } from '../lib/format'
import { useAuth } from '../lib/auth'
import { errorText, useToast } from '../lib/act'
import { navigation } from '../lib/nav'
import { get } from '../lib/api'
import { Logo } from './Logo'
import { NotificationsPanel } from './NotificationsPanel'
import { ThemeToggle } from './ThemeToggle'

type Inbox = { unreadCount: number }

export function AppLayout() {
  const { me, has, logout, switchCompany } = useAuth()
  const [menu, setMenu] = useState(false)
  const [bell, setBell] = useState(false)
  const location = useLocation()
  const toast = useToast()
  const navigate = useNavigate()
  const inbox = useQuery({ queryKey: ['notifications', 'count'], queryFn: () => get<Inbox>('/me/notifications?unreadOnly=true'), refetchInterval: 60_000, enabled: !!me?.activeCompany })

  useEffect(() => setMenu(false), [location.pathname])
  if (!me) return null

  const groups = navigation
    .map((g) => ({ ...g, items: g.items.filter((i) => i.show(me, has)) }))
    .filter((g) => g.items.length > 0)

  const sidebar = (
    <nav aria-label="Main" className="flex h-full flex-col gap-6 overflow-y-auto px-4 py-6">
      <Logo className="px-2" />
      {me.memberships.length > 1 && (
        <label className="block px-2">
          <span className="mb-1 block text-xs text-muted">Company</span>
          <select
            className="field min-h-9 text-sm"
            value={me.activeCompany?.companyId ?? ''}
            onChange={async (e) => {
              try {
                await switchCompany(e.target.value)
                navigate('/app')
              } catch (error) {
                toast(errorText(error), true)
              }
            }}
          >
            {me.memberships.map((m) => (
              <option key={m.companyId} value={m.companyId}>
                {m.companyName}
              </option>
            ))}
          </select>
        </label>
      )}
      {groups.map((g) => (
        <div key={g.title}>
          <div className="mb-2 px-2 text-[11px] uppercase tracking-wider text-muted">{g.title}</div>
          <ul className="space-y-0.5">
            {g.items.map((item) => (
              <li key={item.to}>
                <NavLink
                  to={item.to}
                  end={item.to === '/app'}
                  className={({ isActive }) =>
                    clsx(
                      'flex min-h-10 items-center gap-3 rounded-sm px-2 text-sm transition-colors',
                      isActive ? 'bg-raised text-ink' : 'text-muted hover:bg-raised/60 hover:text-ink',
                    )
                  }
                >
                  <item.icon className="h-4 w-4" aria-hidden />
                  {item.label}
                </NavLink>
              </li>
            ))}
          </ul>
        </div>
      ))}
    </nav>
  )

  return (
    <div className="min-h-screen lg:grid lg:grid-cols-[248px_1fr]">
      <a href="#main" className="sr-only focus:not-sr-only focus:fixed focus:left-4 focus:top-4 focus:z-50 btn btn-primary">
        Skip to content
      </a>
      <aside className="sticky top-0 hidden h-screen border-r border-line bg-bg lg:block">{sidebar}</aside>
      {menu && (
        <div className="fixed inset-0 z-40 bg-bg lg:hidden">
          <button className="btn btn-ghost absolute right-4 top-4" onClick={() => setMenu(false)} aria-label="Close menu">
            <X className="h-4 w-4" />
          </button>
          {sidebar}
        </div>
      )}
      <div className="min-w-0">
        <header className="sticky top-0 z-30 flex h-16 items-center justify-between gap-4 border-b border-line bg-bg/90 px-4 backdrop-blur md:px-8">
          <div className="flex items-center gap-3">
            <button className="btn btn-ghost px-3 lg:hidden" onClick={() => setMenu(true)} aria-label="Open menu" aria-expanded={menu}>
              <Menu className="h-4 w-4" />
            </button>
            <span className="truncate text-sm text-muted">{me.activeCompany?.displayName ?? 'Platform'}</span>
          </div>
          <div className="flex items-center gap-2">
            {me.activeCompany && (
              <button className="btn btn-ghost relative px-3" onClick={() => setBell((b) => !b)} aria-label="Notifications" aria-expanded={bell}>
                <Bell className="h-4 w-4" />
                {(inbox.data?.unreadCount ?? 0) > 0 && (
                  <span className="num absolute -right-1 -top-1 min-w-5 rounded-full bg-accent px-1 text-[11px] text-accent-ink">{inbox.data?.unreadCount}</span>
                )}
              </button>
            )}
            <ThemeToggle />
            <div className="hidden text-right sm:block">
              <div className="text-sm text-ink">{me.fullName}</div>
              <div className="text-xs text-muted">{me.activeCompany?.roles.map((r) => roleNames[r] ?? r).join(', ')}</div>
            </div>
            <button
              className="btn btn-ghost px-3"
              aria-label="Sign out"
              onClick={async () => {
                try {
                  await logout()
                  navigate('/login')
                } catch {
                  toast('You are still signed in. Check your connection and sign out again.', true)
                }
              }}
            >
              <LogOut className="h-4 w-4" />
            </button>
          </div>
          {bell && <NotificationsPanel onClose={() => setBell(false)} />}
        </header>
        <main id="main" className="mx-auto max-w-7xl px-4 py-8 md:px-8 md:py-10">
          <Outlet key={me.activeCompany?.companyId ?? 'platform'} />
        </main>
      </div>
    </div>
  )
}
