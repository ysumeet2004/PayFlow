import { useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router'
import { patch, post, upload } from '../../lib/api'
import { useAct } from '../../lib/act'
import { useGet } from '../../lib/hooks'
import { dateTime } from '../../lib/format'
import type { ImportBatch, ImportRow } from '../../lib/types'
import { Badge, Card, Empty, Loadable, PageHeader, Stat, Table } from '../../components/ui'
import { FormModal } from '../../components/FormModal'
import { ImportRows, Templates, Upload } from '../../components/Upload'
import { FileSpreadsheet } from 'lucide-react'

const columns = ['employee_code', 'first_name', 'last_name', 'email', 'phone', 'date_of_birth', 'employment_type', 'hire_date', 'department', 'designation', 'location', 'manager_code', 'monthly_ctc']
const heading = (c: string) => (c.charAt(0).toUpperCase() + c.slice(1)).replace(/_/g, ' ')

export function ImportPeople() {
  const navigate = useNavigate()
  const { act, busy } = useAct()
  const batches = useGet<ImportBatch[]>('/employees/import')
  return (
    <>
      <Link to="/app/employees" className="mb-4 inline-block text-sm text-muted hover:text-ink">Back to people</Link>
      <PageHeader title="Import people" subtitle="Nothing is added until you have checked the rows and confirmed." actions={<Templates path="/employees/import/template" />} />
      <Upload label="Drop a file here or choose one" busy={busy} onFile={(file) => act(async () => navigate('/app/employees/import/' + (await upload<ImportBatch>('/employees/import/preview', file)).id))} />
      <Card title="Earlier imports" className="mt-8">
        <Loadable q={batches}>
          <Table
            rows={batches.data ?? []}
            rowKey={(b) => b.id}
            onRow={(b) => navigate('/app/employees/import/' + b.id)}
            empty={<Empty icon={FileSpreadsheet} title="No imports yet">Upload a CSV to add many people at once. You can check every row before anything is saved.</Empty>}
            columns={[
              { key: 'file', header: 'File', cell: (b) => b.fileName },
              { key: 'when', header: 'Uploaded', cell: (b) => dateTime(b.createdAt) },
              { key: 'rows', header: 'Rows', align: 'right', cell: (b) => b.receivedCount },
              { key: 'made', header: 'Added', align: 'right', cell: (b) => b.createdCount ?? '—' },
              { key: 'status', header: 'Status', cell: (b) => <Badge status={b.status} /> },
            ]}
          />
        </Loadable>
      </Card>
    </>
  )
}

export function ImportReview() {
  const { batchId = '' } = useParams()
  const { act, busy } = useAct()
  const batch = useGet<ImportBatch>('/employees/import/' + batchId)
  const [row, setRow] = useState<ImportRow | null>(null)
  const b = batch.data
  const open = b?.status === 'PREVIEWED'
  return (
    <>
      <Link to="/app/employees/import" className="mb-4 inline-block text-sm text-muted hover:text-ink">Back to imports</Link>
      <Loadable q={batch}>
        {b && (
          <>
            <PageHeader
              title={b.fileName}
              subtitle={open ? `Expires ${dateTime(b.expiresAt)}` : <Badge status={b.status} />}
              actions={
                open && (
                  <>
                    <button className="btn btn-danger" disabled={busy} onClick={() => act(() => post(`/employees/import/${b.id}/cancel`, { version: b.version }), 'Import cancelled')}>Cancel import</button>
                    <button className="btn btn-primary" disabled={busy || b.validCount === 0} onClick={() => act(() => post(`/employees/import/${b.id}/confirm`, { skipInvalid: b.invalidCount > 0 }), 'Import finished')}>
                      {b.invalidCount > 0 ? `Add ${b.validCount}, skip ${b.invalidCount}` : `Add ${b.validCount} people`}
                    </button>
                  </>
                )
              }
            />
            <div className="mb-6 grid gap-4 sm:grid-cols-3">
              <Stat label="Rows" value={b.receivedCount} />
              {b.createdCount != null ? <Stat label="Added" value={b.createdCount} tone="good" /> : <Stat label="Ready" value={b.validCount} tone="good" />}
              {b.createdCount != null ? <Stat label="Skipped" value={b.skippedCount ?? 0} /> : <Stat label="Need fixing" value={b.invalidCount} tone={b.invalidCount ? 'bad' : undefined} />}
            </div>
            <Card>
              <ImportRows rows={b.rows ?? []} onRow={open ? setRow : undefined} columns={['first_name', 'last_name', 'email', 'department', 'hire_date', 'monthly_ctc'].map((key) => ({ key, header: heading(key) }))} />
            </Card>
            {row && (
              <FormModal
                title={`Row ${row.rowNumber}`}
                wide
                fields={columns.map((name) => ({ name, label: heading(name) }))}
                initial={row.data}
                submitLabel="Check again"
                done="Row updated"
                onClose={() => setRow(null)}
                onSubmit={(_p, values) => patch(`/employees/import/${b.id}/rows/${row.rowNumber}`, { data: values, version: b.version })}
              />
            )}
          </>
        )}
      </Loadable>
    </>
  )
}
