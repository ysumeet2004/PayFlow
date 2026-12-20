import { keepPreviousData, useQuery } from '@tanstack/react-query'
import { get, getPage } from './api'
import { useAuth } from './auth'
import type { Department, Designation, Employee, Location } from './types'

export function useGet<T>(path: string | null | false | undefined, fresh = false) {
  return useQuery({ queryKey: ['get', path], queryFn: () => get<T>(path as string), enabled: !!path, refetchOnMount: fresh ? 'always' : true })
}

export function usePage<T>(path: string) {
  return useQuery({ queryKey: ['page', path], queryFn: () => getPage<T>(path), placeholderData: keepPreviousData })
}

async function everyPage<T>(path: string) {
  const all: T[] = []
  for (let page = 0; ; page++) {
    const result = await getPage<T>(path + (path.includes('?') ? '&' : '?') + `page=${page}&size=100`)
    all.push(...result.items)
    if (!result.meta || page + 1 >= result.meta.totalPages) return all
  }
}

export function useAll<T>(path: string | false) {
  return useQuery({ queryKey: ['all', path], queryFn: () => everyPage<T>(path as string), enabled: !!path })
}

export function useEmployeeOptions(enabled = true) {
  const people = useAll<Employee>(enabled && '/employees')
  return (people.data ?? []).filter((e) => !['TERMINATED', 'PENDING_REVIEW'].includes(e.employmentStatus)).map((e) => ({ value: e.id, label: `${e.fullName} (${e.employeeCode})` }))
}

export function useOrgOptions() {
  const { hasAny } = useAuth()
  const on = hasAny('org:read', 'org:manage')
  const departments = useAll<Department>(on && '/departments?status=ACTIVE')
  const designations = useGet<Designation[]>(on && '/designations')
  const locations = useGet<Location[]>(on && '/locations')
  return {
    departments: (departments.data ?? []).map((d) => ({ value: d.id, label: d.name })),
    designations: (designations.data ?? []).map((d) => ({ value: d.id, label: d.title })),
    locations: (locations.data ?? []).map((l) => ({ value: l.id, label: l.name })),
  }
}
