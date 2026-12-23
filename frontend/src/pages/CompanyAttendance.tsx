import { useState } from 'react'
import { ApiError, del, get, put, query, upload } from '../lib/api'
import { useAct } from '../lib/act'
import { useAuth } from '../lib/auth'
import { useEmployeeOptions, useGet } from '../lib/hooks'
import { date, duration, label, time, toClock, shift, today } from '../lib/format'
import type { AttendanceImport, AttendanceMonth, AttendanceRecord } from '../lib/types'
import { Badge, Card, Empty, ErrorNote, Input, Loadable, Modal, PageHeader, Select, Table } from '../components/ui'
import { FormModal, options, type FieldDef } from '../components/FormModal'
import { ImportRows, Templates, Upload } from '../components/Upload'
import { CalendarCheck } from 'lucide-react'

const statuses = ['PRESENT', 'ABSENT', 'HALF_DAY', 'ON_LEAVE', 'HOLIDAY', 'WEEKEND']

function ImportDialog({ onClose }: { onClose: () => void }) {
  const { act, busy } = useAct()
  const [file, setFile] = useState<File | null>(null)
  const [preview, setPreview] = useState<AttendanceImport | null>(null)
  const [problem, setProblem] = useState<unknown>(null)
  return (
    <Modal title="Import attendance" open onClose={onClose} wide>
      <div className="space-y-5">
        <div className="flex flex-wrap gap-2"><Templates path="/attendance/import/template" /></div>
        <Upload
          label={file ? file.name : 'Drop a file here or choose one'}
          busy={busy}
          onFile={(chosen) =>
            act(async () => {
              setPreview(null)
              setProblem(null)
              setFile(chosen)
              try {
                setPreview(await upload<AttendanceImport>('/attendance/import/preview', chosen))
              } catch (error) {
                setProblem(error)
              }
            })
          }
        />
        <ErrorNote error={problem} />
        {preview && file && (
          <>
            <ImportRows rows={preview.rows} columns={[{ key: 'employee_code', header: 'Code' }, { key: 'work_date', header: 'Date' }, { key: 'status', header: 'Status' }, { key: 'clock_in', header: 'In' }, { key: 'clock_out', header: 'Out' }]} />
            <div className="flex justify-end">
              <button
                className="btn btn-primary"
                disabled={busy || preview.validCount === 0}
                onClick={() =>
                  act(async () => {
                    await upload(`/attendance/import/confirm?skipInvalid=${preview.invalidCount > 0}`, file)
                    onClose()
                  }, 'Attendance imported')
                }
              >
                {preview.invalidCount ? `Import ${preview.validCount}, skip ${preview.invalidCount}` : `Import ${preview.validCount} rows`}
              </button>
            </div>
          </>
        )}
      </div>
    </Modal>
  )
}

export function CompanyAttendance() {
  const { has, me } = useAuth()
  const manage = has('attendance:manage')
  const self = me?.activeCompany?.employeeId
  const { act, busy } = useAct()
  const people = useEmployeeOptions()
  const [filter, setFilter] = useState({ from: today(), to: today(), employeeId: '', status: '' })
  const [dialog, setDialog] = useState<AttendanceRecord | 'new' | 'import' | null>(null)
  const monthOf = (employeeId: string, day: string) => get<AttendanceMonth>(`/attendance/employees/${employeeId}/month?month=${day.slice(0, 7)}`)
  const valid = !!filter.from && !!filter.to && filter.from <= filter.to
  const records = useGet<AttendanceRecord[]>(valid && '/attendance' + query(filter))
  const record = dialog && typeof dialog === 'object' ? dialog : undefined
  const fields: FieldDef[] = [
    ...(record ? [] : [
      { name: 'employeeId', label: 'Person', type: 'select' as const, required: true, options: people.filter((p) => p.value !== self) },
      { name: 'workDate', label: 'Date', type: 'date' as const, required: true, max: today() },
    ]),
    { name: 'status', label: 'Status', type: 'select', required: true, options: options('PRESENT', 'ABSENT', 'HALF_DAY', 'HOLIDAY', 'WEEKEND') },
    { name: 'in', label: 'Checked in', type: 'time', show: (v) => v.status === 'PRESENT' || v.status === 'HALF_DAY' },
    { name: 'out', label: 'Checked out', type: 'time', hint: 'Earlier than check-in means the next day', show: (v) => v.status === 'PRESENT' || v.status === 'HALF_DAY' },
    { name: 'note', label: 'Note', type: 'textarea', maxLength: 300 },
  ]
  return (
    <>
      <PageHeader title="Attendance" subtitle="A working day with no record follows your payroll settings." actions={manage && <><button className="btn btn-ghost" onClick={() => setDialog('import')}>Import</button><button className="btn btn-primary" onClick={() => setDialog('new')}>Add record</button></>} />
      <Card>
        <div className="mb-5 grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
          <Input label="From" type="date" value={filter.from} onChange={(e) => setFilter({ ...filter, from: e.target.value })} />
          <Input label="To" type="date" value={filter.to} error={valid ? undefined : 'Pick a range that ends after it starts'} onChange={(e) => setFilter({ ...filter, to: e.target.value })} />
          <Select label="Person" value={filter.employeeId} onChange={(e) => setFilter({ ...filter, employeeId: e.target.value })}><option value="">Everyone</option>{people.map((p) => <option key={p.value} value={p.value}>{p.label}</option>)}</Select>
          <Select label="Status" value={filter.status} onChange={(e) => setFilter({ ...filter, status: e.target.value })}><option value="">Any status</option>{statuses.map((s) => <option key={s} value={s}>{label(s)}</option>)}</Select>
        </div>
        <Loadable q={records}>
          <Table
            rows={records.data ?? []}
            rowKey={(r) => r.id}
            empty={<Empty icon={CalendarCheck} title="No records in this range">Try a wider date range, or check that people are clocking in.</Empty>}
            columns={[
              { key: 'who', header: 'Person', cell: (r) => r.employeeName },
              { key: 'date', header: 'Date', cell: (r) => date(r.workDate) },
              { key: 'status', header: 'Status', cell: (r) => <Badge status={r.status} /> },
              { key: 'time', header: 'Hours', cell: (r) => r.clockInAt ? <span className="num">{time(r.clockInAt, r.timezone)} – {time(r.clockOutAt, r.timezone)}<span className="block text-xs text-muted">{duration(r.workedMinutes)}{r.overtimeMinutes > 0 && `, ${duration(r.overtimeMinutes)} over`}</span></span> : '—' },
              { key: 'src', header: 'Source', cell: (r) => <>{label(r.source)}{r.note && <span className="block text-xs text-muted">{r.note}</span>}</> },
              {
                key: 'act',
                header: '',
                align: 'right',
                cell: (r) => manage && r.employeeId !== self && r.source !== 'LEAVE' && (
                  <div className="flex justify-end gap-2">
                    <button className="btn btn-ghost" disabled={busy} onClick={() => setDialog(r)}>Edit</button>
                    <button className="btn btn-danger" disabled={busy} onClick={() => act(() => del(`/attendance/${r.id}?version=${r.version}`), 'Record deleted')}>Delete</button>
                  </div>
                ),
              },
            ]}
          />
        </Loadable>
      </Card>
      {dialog === 'import' && <ImportDialog onClose={() => setDialog(null)} />}
      {(dialog === 'new' || record) && (
        <FormModal
          title={record ? `${record.employeeName}, ${date(record.workDate)}` : 'Add attendance'}
          fields={fields}
          initial={record ? { ...record, in: toClock(record.clockInAt, record.timezone), out: toClock(record.clockOutAt, record.timezone) } : { workDate: today(), status: 'PRESENT' }}
          done="Attendance saved"
          onClose={() => setDialog(null)}
          onSubmit={async (p) => {
            const workDate = record?.workDate ?? (p.workDate as string)
            const employeeId = record?.employeeId ?? (p.employeeId as string)
            const month = await monthOf(employeeId, workDate)
            if (!record && month.days.some((d) => d.date === workDate && d.record)) throw new ApiError(409, 'This person already has a record for that day. Edit it from the list instead.')
            return put('/attendance', { employeeId, workDate, status: p.status, note: p.note, ...shift(workDate, p.in, p.out, month.timezone), version: record?.version })
          }}
        />
      )}
    </>
  )
}
