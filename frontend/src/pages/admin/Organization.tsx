import { useState } from 'react'
import { del, post, put } from '../../lib/api'
import { useAct } from '../../lib/act'
import { useAuth } from '../../lib/auth'
import { useAll, useEmployeeOptions, useGet, useOrgOptions } from '../../lib/hooks'
import { timezoneOptions, weekdayOptions } from '../../lib/fields'
import { date, duration, today } from '../../lib/format'
import type { Department, Designation, Holiday, JobLevel, Location, WorkSchedule } from '../../lib/types'
import { Badge, Card, Empty, Loadable, PageHeader, Select, Table, Tabs, type Column } from '../../components/ui'
import { FormModal, type FieldDef, type Payload } from '../../components/FormModal'
import { Layers, CalendarDays } from 'lucide-react'

type Item = { id: string; status: string; version: number }

function Catalog<T extends Item>({ title, noun, path, listPath, columns, fields, initial, name }: { title: string; noun: string; path: string; listPath?: string; columns: Column<T>[]; fields: FieldDef[]; initial?: object; name: (item: T) => string }) {
  const manage = useAuth().has('org:manage')
  const { act, busy } = useAct()
  const list = useAll<T>(listPath ?? path + '?includeArchived=true')
  const [editing, setEditing] = useState<T | 'new' | null>(null)
  const save = (p: Payload) => (editing === 'new' ? post(path, p) : put(`${path}/${editing?.id}`, { ...p, version: editing?.version }))
  return (
    <Card title={title} action={manage && <button className="btn btn-primary" onClick={() => setEditing('new')}>Add {noun}</button>}>
      <Loadable q={list}>
        <Table
          rows={list.data ?? []}
          rowKey={(i) => i.id}
          empty={<Empty icon={Layers} title={`No ${title.toLowerCase()} yet`}>Add the first one and it becomes available on every person's profile.</Empty>}
          columns={[
            ...columns,
            { key: 'status', header: 'Status', cell: (i) => <Badge status={i.status} /> },
            {
              key: 'act',
              header: '',
              align: 'right',
              cell: (i) => manage && (
                <div className="flex justify-end gap-2">
                  {i.status === 'ACTIVE' && <button className="btn btn-ghost" aria-label={`Edit ${name(i)}`} onClick={() => setEditing(i)}>Edit</button>}
                  <button className="btn btn-ghost" disabled={busy} aria-label={`${i.status === 'ACTIVE' ? 'Archive' : 'Restore'} ${name(i)}`} onClick={() => act(() => post(`${path}/${i.id}/${i.status === 'ACTIVE' ? 'archive' : 'restore'}`), i.status === 'ACTIVE' ? `${name(i)} archived` : `${name(i)} restored`)}>{i.status === 'ACTIVE' ? 'Archive' : 'Restore'}</button>
                </div>
              ),
            },
          ]}
        />
      </Loadable>
      {editing && <FormModal title={editing === 'new' ? `Add ${noun}` : `Edit ${name(editing)}`} fields={fields} initial={editing === 'new' ? initial : editing} done="Saved" onClose={() => setEditing(null)} onSubmit={save} />}
    </Card>
  )
}

export function Departments() {
  const { hasAny } = useAuth()
  const org = useOrgOptions()
  const people = useEmployeeOptions(hasAny('employee:read', 'employee:manage'))
  return (
    <Catalog<Department>
      title="Departments"
      noun="department"
      path="/departments"
      listPath="/departments"
      name={(d) => d.name}
      columns={[
        { key: 'n', header: 'Name', cell: (d) => <>{d.name}{d.code && <span className="block text-xs text-muted">{d.code}</span>}</> },
        { key: 'p', header: 'Part of', cell: (d) => d.parentName ?? '—' },
        { key: 'h', header: 'Head', cell: (d) => d.headEmployeeName ?? '—' },
        { key: 'c', header: 'People', align: 'right', cell: (d) => d.employeeCount },
      ]}
      fields={[
        { name: 'name', label: 'Name', required: true, maxLength: 80 },
        { name: 'code', label: 'Code', maxLength: 20 },
        { name: 'parentId', label: 'Part of', type: 'select', options: org.departments },
        { name: 'headEmployeeId', label: 'Head', type: 'select', options: people },
        { name: 'description', label: 'Description', type: 'textarea' },
      ]}
    />
  )
}

function Roles() {
  const levels = useGet<JobLevel[]>('/job-levels')
  return (
    <div className="space-y-6">
      <Catalog<Designation>
        title="Designations"
        noun="designation"
        path="/designations"
        name={(d) => d.title}
        columns={[
          { key: 'n', header: 'Title', cell: (d) => <>{d.title}{d.code && <span className="block text-xs text-muted">{d.code}</span>}</> },
          { key: 'l', header: 'Level', cell: (d) => d.jobLevelName ?? '—' },
          { key: 'c', header: 'People', align: 'right', cell: (d) => d.employeeCount },
        ]}
        fields={[
          { name: 'title', label: 'Title', required: true, maxLength: 80 },
          { name: 'code', label: 'Code', maxLength: 20 },
          { name: 'jobLevelId', label: 'Level', type: 'select', options: (levels.data ?? []).map((l) => ({ value: l.id, label: l.name })) },
          { name: 'description', label: 'Description', type: 'textarea' },
        ]}
      />
      <Catalog<JobLevel>
        title="Job levels"
        noun="level"
        path="/job-levels"
        name={(l) => l.name}
        columns={[
          { key: 'r', header: 'Rank', cell: (l) => <span className="num">{l.rank}</span> },
          { key: 'n', header: 'Name', cell: (l) => <>{l.name}<span className="block text-xs text-muted">{l.code}</span></> },
          { key: 'c', header: 'Designations', align: 'right', cell: (l) => l.designationCount },
        ]}
        fields={[{ name: 'name', label: 'Name', required: true, maxLength: 80 }, { name: 'code', label: 'Code', required: true, maxLength: 20 }, { name: 'rank', label: 'Rank', type: 'int', required: true, min: 1, max: 100 }]}
      />
    </div>
  )
}

function Locations() {
  const zone = useAuth().me?.activeCompany?.timezone
  return (
    <Catalog<Location>
      title="Locations"
      noun="location"
      path="/locations"
      name={(l) => l.name}
      initial={{ timezone: zone }}
      columns={[
        { key: 'n', header: 'Name', cell: (l) => <>{l.name}<span className="block text-xs text-muted">{[l.city, l.countryCode].filter(Boolean).join(', ')}</span></> },
        { key: 't', header: 'Time zone', cell: (l) => l.timezone.replace(/_/g, ' ') },
        { key: 'c', header: 'People', align: 'right', cell: (l) => l.employeeCount },
      ]}
      fields={[
        { name: 'name', label: 'Name', required: true, maxLength: 80 },
        { name: 'timezone', label: 'Time zone', type: 'select', required: true, options: timezoneOptions },
        { name: 'addressLine1', label: 'Address', maxLength: 200 },
        { name: 'addressLine2', label: 'Address line 2', maxLength: 200 },
        { name: 'city', label: 'City', maxLength: 100 },
        { name: 'state', label: 'State', maxLength: 100 },
        { name: 'postalCode', label: 'Postal code', maxLength: 20 },
        { name: 'countryCode', label: 'Country code', maxLength: 2, hint: 'Two capital letters, such as IN' },
      ]}
    />
  )
}

function Schedules() {
  const manage = useAuth().has('org:manage')
  const zone = useAuth().me?.activeCompany?.timezone
  const { act, busy } = useAct()
  return (
    <Catalog<WorkSchedule>
      title="Work schedules"
      noun="schedule"
      path="/work-schedules"
      name={(s) => s.name}
      initial={{ timezone: zone, expectedMinutes: 480, workingDays: weekdayOptions.slice(0, 5).map((d) => d.value) }}
      columns={[
        { key: 'n', header: 'Name', cell: (s) => <>{s.name}<span className="block text-xs text-muted">{s.timezone.replace(/_/g, ' ')}</span></> },
        { key: 'd', header: 'Days', cell: (s) => weekdayOptions.filter((d) => s.workingDays.includes(d.value)).map((d) => d.label).join(', ') },
        { key: 'h', header: 'Day', align: 'right', cell: (s) => duration(s.expectedMinutes) },
        { key: 'def', header: 'Default', cell: (s) => s.isDefault ? 'Yes' : manage && s.status === 'ACTIVE' && <button className="btn btn-ghost" disabled={busy} onClick={() => act(() => post(`/work-schedules/${s.id}/make-default`), `${s.name} is now the default`)}>Make default</button> },
      ]}
      fields={[
        { name: 'name', label: 'Name', required: true, maxLength: 80 },
        { name: 'timezone', label: 'Time zone', type: 'select', required: true, options: timezoneOptions },
        { name: 'expectedMinutes', label: 'Minutes in a working day', type: 'int', required: true, min: 1, max: 1440 },
        { name: 'workingDays', label: 'Working days', type: 'checks', options: weekdayOptions },
      ]}
    />
  )
}

function Holidays() {
  const manage = useAuth().has('org:manage')
  const { act, busy } = useAct()
  const thisYear = Number(today().slice(0, 4))
  const [year, setYear] = useState(thisYear)
  const [adding, setAdding] = useState(false)
  const holidays = useGet<Holiday[]>('/holidays?year=' + year)
  const org = useOrgOptions()
  return (
    <Card title="Holidays" action={manage && <button className="btn btn-primary" onClick={() => setAdding(true)}>Add holiday</button>}>
      <div className="mb-5 max-w-40"><Select label="Year" value={year} onChange={(e) => setYear(Number(e.target.value))}>{[thisYear - 1, thisYear, thisYear + 1].map((y) => <option key={y} value={y}>{y}</option>)}</Select></div>
      <Loadable q={holidays}>
        <Table
          rows={holidays.data ?? []}
          rowKey={(h) => h.id}
          empty={<Empty icon={CalendarDays} title={`No holidays in ${year}`}>Holidays are not counted as leave or as working days.</Empty>}
          columns={[
            { key: 'd', header: 'Date', cell: (h) => date(h.date) },
            { key: 'n', header: 'Holiday', cell: (h) => h.name },
            { key: 'l', header: 'Where', cell: (h) => h.locationName ?? 'Everywhere' },
            { key: 'act', header: '', align: 'right', cell: (h) => manage && <button className="btn btn-danger" disabled={busy} aria-label={`Remove ${h.name}`} onClick={() => act(() => del('/holidays/' + h.id), 'Holiday removed')}>Remove</button> },
          ]}
        />
      </Loadable>
      {adding && <FormModal title="Add holiday" fields={[{ name: 'date', label: 'Date', type: 'date', required: true }, { name: 'name', label: 'Name', required: true, maxLength: 80 }, { name: 'locationId', label: 'Only at', type: 'select', options: org.locations, placeholder: 'Everywhere', wide: true }]} done="Holiday added" onClose={() => setAdding(false)} onSubmit={(p) => post('/holidays', p)} />}
    </Card>
  )
}

export function Organization() {
  const [tab, setTab] = useState<'departments' | 'roles' | 'locations' | 'schedules' | 'holidays'>('departments')
  return (
    <>
      <PageHeader title="Organization" subtitle="Archived items stay on old records but cannot be chosen again." />
      <Tabs tabs={[{ id: 'departments', label: 'Departments' }, { id: 'roles', label: 'Designations' }, { id: 'locations', label: 'Locations' }, { id: 'schedules', label: 'Schedules' }, { id: 'holidays', label: 'Holidays' }]} value={tab} onChange={setTab} />
      {tab === 'departments' && <Departments />}
      {tab === 'roles' && <Roles />}
      {tab === 'locations' && <Locations />}
      {tab === 'schedules' && <Schedules />}
      {tab === 'holidays' && <Holidays />}
    </>
  )
}
