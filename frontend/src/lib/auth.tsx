import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import { useQueryClient } from '@tanstack/react-query'
import { applySession, post, restoreSession, setSessionListener, type AuthResponse, type Me } from './api'
import { setZone } from './format'

type AuthState = {
  me: Me | null
  ready: boolean
  has: (permission: string) => boolean
  hasAny: (...permissions: string[]) => boolean
  login: (email: string, password: string) => Promise<Me>
  register: (body: { fullName: string; email: string; password: string; companyName: string }) => Promise<Me>
  acceptInvite: (body: { token: string; fullName?: string; password?: string }) => Promise<Me>
  switchCompany: (companyId: string) => Promise<void>
  logout: () => Promise<void>
  reload: () => Promise<void>
}

const AuthContext = createContext<AuthState | null>(null)

export function AuthProvider({ children }: { children: ReactNode }) {
  const [me, setMe] = useState<Me | null>(null)
  const [ready, setReady] = useState(false)

  const queryClient = useQueryClient()
  const scope = useRef('')

  useEffect(() => {
    setSessionListener((s) => {
      const next = s ? `${s.me.userId}:${s.me.activeCompany?.companyId ?? ''}` : ''
      if (next !== scope.current) {
        scope.current = next
        queryClient.clear()
      }
      setZone(s?.me.activeCompany?.timezone)
      setMe(s?.me ?? null)
    })
    restoreSession()
      .catch(() => false)
      .finally(() => setReady(true))
  }, [queryClient])

  const start = useCallback(async (path: string, body: unknown) => {
    const session = await post<AuthResponse>(path, body)
    applySession(session)
    return session.me
  }, [])

  const value = useMemo<AuthState>(() => {
    const permissions = new Set(me?.activeCompany?.permissions ?? [])
    return {
      me,
      ready,
      has: (p) => permissions.has(p),
      hasAny: (...ps) => ps.some((p) => permissions.has(p)),
      login: (email, password) => start('/auth/login', { email, password }),
      register: (body) => start('/auth/register', body),
      acceptInvite: (body) => start('/invitations/accept', body),
      switchCompany: async (companyId) => {
        await start('/auth/switch-company', { companyId })
      },
      logout: async () => {
        await post('/auth/logout')
        applySession(null)
      },
      reload: async () => {
        await restoreSession()
      },
    }
  }, [me, ready, start])

  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>
}

export function useAuth() {
  const ctx = useContext(AuthContext)
  if (!ctx) throw new Error('useAuth outside AuthProvider')
  return ctx
}
