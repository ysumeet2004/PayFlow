import { useState } from 'react'
import { useQueryClient } from '@tanstack/react-query'
import { post } from '../lib/api'
import { useDownload } from '../lib/act'
import { useAuth } from '../lib/auth'
import { useGet } from '../lib/hooks'
import { dateTime, label, monthEnd, thisMonth, today } from '../lib/format'
import type { Batch, ReportDefinition, ReportJob, Run } from '../lib/types'
import { Card, Empty, Loadable, PageHeader, Table } from '../components/ui'
import { FormModal, type FieldDef } from '../components/FormModal'
import { FileText } from 'lucide-react'

const permissions: Record<string, string> = { ADMIN: 'report:admin', HR: 'report:hr', PAYROLL: 'report:payroll', FINANCE: 'report:finance', TEAM: 'report:team' }
const audienceName: Record<string, string> = { ADMIN: 'Company admin', HR: 'HR', PAYROLL: 'Payroll', FINANCE: 'Finance', TEAM: 'My team' }
const formats = [{ value: 'XLSX', label: 'Excel' }, { value: 'CSV', label: 'CSV' }, { value: 'PDF', label: 'PDF' }]

export function Reports() {
  const { has } = useAuth()
  const client = useQueryClient()
  const { busy, download } = useDownload()
  const catalogue = useGet<ReportDefinition[]>('/reports/catalogue')
  const jobs = useGet<ReportJob[]>('/reports')
  const [chosen, setChosen] = useState<ReportDefinition | null>(null)
  const runs = useGet<Run[]>(chosen?.parameters.includes('runId') && has('payroll_run:read') && '/payroll-runs')
  const batches = useGet<Batch[]>(chosen?.parameters.includes('batchId') && has('payment:read') && '/payment-batches')
  const audiences = (chosen?.audiences ?? []).filter((a) => has(permissions[a]))
  const params: Record<string, FieldDef> = {
    from: { name: 'from', label: 'From', type: 'date', required: true },
    to: { name: 'to', label: 'To', type: 'date', required: true },
    year: { name: 'year', label: 'Year', type: 'int', required: true, min: 2000, max: 2100 },
    runId: { name: 'runId', label: 'Payroll run', type: 'select', required: true, wide: true, options: (runs.data ?? []).filter((r) => r.status !== 'VOID' && r.status !== 'DRAFT').map((r) => ({ value: r.id, label: `${r.periodCode}, ${label(r.status).toLowerCase()}` })) },
    batchId: { name: 'batchId', label: 'Payment batch', type: 'select', required: true, wide: true, options: (batches.data ?? []).map((b) => ({ value: b.id, label: `${b.periodCode}, ${label(b.status).toLowerCase()}` })) },
  }
  const groups = Object.entries(
    (catalogue.data ?? []).reduce<Record<string, ReportDefinition[]>>((all, d) => {
      const group = d.audiences.find((a) => has(permissions[a])) ?? 'HR'
      return { ...all, [group === 'ADMIN' ? 'HR' : group]: [...(all[group === 'ADMIN' ? 'HR' : group] ?? []), d] }
    }, {}),
  )
  return (
    <>
      <PageHeader title="Reports" subtitle="Files are made when you download them, so a later download can show newer numbers." />
      <Loadable q={catalogue}>
        <div className="space-y-8">
          {groups.map(([group, list]) => (
            <section key={group} aria-labelledby={'reports-' + group}>
              <h2 id={'reports-' + group} className="mb-3 text-lg">{group === 'HR' ? 'People' : audienceName[group]}</h2>
              <ul className="grid gap-px overflow-hidden rounded-md border border-line bg-line sm:grid-cols-2">
                {list.map((d) => (
                  <li key={d.code} className="bg-surface last:odd:col-span-full">
                    <button className="h-full w-full cursor-pointer px-5 py-4 text-left transition-colors hover:bg-raised" onClick={() => setChosen(d)}>
                      <span className="text-sm">{d.name}</span>
                      <span className="mt-1 block text-xs text-muted">{d.description}</span>
                    </button>
                  </li>
                ))}
              </ul>
            </section>
          ))}
        </div>
      </Loadable>
      <Card title="Made by you" className="mt-10">
        <Loadable q={jobs}>
          <Table
            rows={jobs.data ?? []}
            rowKey={(j) => j.id}
            empty={<Empty icon={FileText} title="No reports yet">Pick a report above. Each one is built fresh when you download it.</Empty>}
            columns={[
              { key: 'n', header: 'Report', cell: (j) => <>{j.name}<span className="block text-xs text-muted">{audienceName[j.audience]}{j.parameters?.from && `, ${j.parameters.from} to ${j.parameters.to}`}{j.parameters?.year && `, ${j.parameters.year}`}</span></> },
              { key: 'r', header: 'Rows', align: 'right', cell: (j) => j.rowCount ?? '—' },
              { key: 't', header: 'Made', cell: (j) => dateTime(j.createdAt) },
              { key: 'd', header: '', align: 'right', cell: (j) => <button className="btn btn-ghost" disabled={busy} onClick={() => download(`/reports/${j.id}/download`)}>Download {j.format}</button> },
            ]}
          />
        </Loadable>
      </Card>
      {chosen && (
        <FormModal
          title={chosen.name}
          intro={chosen.description}
          fields={[
            ...chosen.parameters.map((p) => params[p] ?? { name: p, label: label(p), required: true }),
            { name: 'format', label: 'File type', type: 'select', required: true, options: formats },
            ...(audiences.length > 1 ? [{ name: 'audience', label: 'Covering', type: 'select' as const, required: true, options: audiences.map((a) => ({ value: a, label: audienceName[a] })) }] : []),
          ]}
          initial={{ from: thisMonth() + '-01', to: monthEnd(thisMonth()), year: today().slice(0, 4), format: 'XLSX', audience: audiences[0] }}
          submitLabel="Make and download"
          onClose={() => setChosen(null)}
          onSubmit={async (p) => {
            const job = await post<ReportJob>('/reports/' + chosen.code, { format: p.format, audience: p.audience ?? audiences[0], parameters: Object.fromEntries(chosen.parameters.map((k) => [k, String(p[k])])) })
            void client.invalidateQueries()
            await download(`/reports/${job.id}/download`)
          }}
        />
      )}
    </>
  )
}
