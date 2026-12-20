export type FieldViolation = { field: string; message: string }

export class ApiError extends Error {
  status: number
  code?: string
  reason?: string
  errors: FieldViolation[]
  constructor(status: number, message: string, code?: string, reason?: string, errors: FieldViolation[] = []) {
    super(message)
    this.status = status
    this.code = code
    this.reason = reason
    this.errors = errors
  }
  fieldError(field: string): string | undefined {
    return this.errors.find((e) => e.field === field)?.message
  }
}

let accessToken: string | null = null
let sessionScope = ''
let refreshing: Promise<boolean> | null = null
let onSession: ((session: AuthResponse | null) => void) | null = null

export type Me = {
  userId: string
  email: string
  fullName: string
  platformAdmin: boolean
  activeCompany?: {
    companyId: string
    displayName: string
    currency: string
    timezone: string
    onboardingStatus: string
    onboardingStep: string
    onboardingCompletedSteps: string[]
    membershipId: string
    employeeId?: string
    roles: string[]
    permissions: string[]
  }
  memberships: { membershipId: string; companyId: string; companyName: string }[]
}

export type AuthResponse = { accessToken: string; expiresAt: string; me: Me }

export function setSessionListener(listener: (session: AuthResponse | null) => void) {
  onSession = listener
}

export function applySession(session: AuthResponse | null) {
  accessToken = session?.accessToken ?? null
  sessionScope = session ? `${session.me.userId}:${session.me.activeCompany?.companyId ?? ''}` : ''
  onSession?.(session)
}

function csrfHeaders(): Record<string, string> {
  const match = document.cookie.split('; ').find((c) => c.startsWith('XSRF-TOKEN='))
  return match ? { 'X-XSRF-TOKEN': decodeURIComponent(match.slice('XSRF-TOKEN='.length)) } : {}
}

async function refreshOnce(): Promise<boolean> {
  if (!document.cookie.includes('XSRF-TOKEN=')) {
    applySession(null)
    return false
  }
  const res = await fetch('/api/v1/auth/refresh', { method: 'POST', credentials: 'include', headers: csrfHeaders() })
  if (res.ok) {
    applySession((await res.json()).data)
    return true
  }
  if (res.status === 401 || res.status === 403) {
    applySession(null)
    return false
  }
  throw new ApiError(res.status, 'PayFlow is not responding. Try again in a moment.')
}

async function refresh(): Promise<boolean> {
  if (!refreshing) {
    const run: Promise<boolean> = navigator.locks ? navigator.locks.request('payflow-refresh', refreshOnce) : refreshOnce()
    refreshing = run.finally(() => {
      refreshing = null
    })
  }
  return refreshing
}

export const restoreSession = refresh

type Options = { method?: string; body?: unknown; form?: FormData; retry?: boolean }

async function raw(path: string, options: Options = {}): Promise<Response> {
  const sentFrom = sessionScope
  const headers: Record<string, string> = options.method && options.method !== 'GET' ? csrfHeaders() : {}
  if (accessToken) headers.Authorization = 'Bearer ' + accessToken
  let body: BodyInit | undefined
  if (options.form) body = options.form
  else if (options.body !== undefined) {
    headers['Content-Type'] = 'application/json'
    body = JSON.stringify(options.body)
  }
  const res = await fetch('/api/v1' + path, { method: options.method ?? 'GET', headers, body, credentials: 'include' })
  if (res.status === 401 && options.retry !== false && !path.startsWith('/auth/')) {
    if (await refresh()) {
      if (sessionScope !== sentFrom) throw new ApiError(409, 'You switched company in another tab. Nothing was saved; check the company and try again.')
      return raw(path, { ...options, retry: false })
    }
  }
  return res
}

export type PageMeta = { page: number; size: number; totalElements: number; totalPages: number }
type Envelope<T> = { data?: T; meta?: PageMeta; message?: string; code?: string; reason?: string; errors?: FieldViolation[] }

async function envelope<T>(path: string, options: Options = {}): Promise<Envelope<T> | null> {
  const res = await raw(path, options)
  let json: Envelope<T> | null = null
  try {
    json = await res.json()
  } catch {
    json = null
  }
  if (!res.ok) {
    throw new ApiError(res.status, json?.message ?? 'Something went wrong', json?.code, json?.reason, json?.errors ?? [])
  }
  return json
}

export async function api<T>(path: string, options: Options = {}): Promise<T> {
  return (await envelope<T>(path, options))?.data as T
}

export async function getPage<T>(path: string): Promise<{ items: T[]; meta?: PageMeta }> {
  const json = await envelope<T[]>(path)
  return { items: json?.data ?? [], meta: json?.meta }
}

export function query(params: Record<string, string | number | boolean | null | undefined>): string {
  const search = new URLSearchParams()
  for (const [key, value] of Object.entries(params)) {
    if (value !== undefined && value !== null && value !== '') search.set(key, String(value))
  }
  const text = search.toString()
  return text ? '?' + text : ''
}

export async function download(path: string): Promise<void> {
  const res = await raw(path)
  if (!res.ok) {
    let message = 'Download failed'
    try {
      message = (await res.json()).message ?? message
    } catch {
      message = 'Download failed'
    }
    throw new ApiError(res.status, message)
  }
  const blob = await res.blob()
  const disposition = res.headers.get('content-disposition') ?? ''
  const match = /filename="?([^";]+)"?/.exec(disposition)
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = match?.[1] ?? 'download'
  document.body.appendChild(a)
  a.click()
  a.remove()
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}

export const get = <T,>(path: string) => api<T>(path)
export const post = <T,>(path: string, body?: unknown) => api<T>(path, { method: 'POST', body: body ?? {} })
export const put = <T,>(path: string, body: unknown) => api<T>(path, { method: 'PUT', body })
export const patch = <T,>(path: string, body: unknown) => api<T>(path, { method: 'PATCH', body })
export const del = <T,>(path: string) => api<T>(path, { method: 'DELETE' })
export const upload = <T,>(path: string, file: File) => {
  const form = new FormData()
  form.append('file', file)
  return api<T>(path, { method: 'POST', form })
}
