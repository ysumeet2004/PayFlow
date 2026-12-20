import { useId, useState } from 'react'
import { useDownload } from '../lib/act'
import type { ImportRow } from '../lib/types'
import { Badge, Table } from './ui'

export function Upload({ label, accept = '.csv,.xlsx', busy, onFile }: { label: string; accept?: string; busy?: boolean; onFile: (file: File) => void }) {
  const id = useId()
  const [over, setOver] = useState(false)
  return (
    <label
      htmlFor={id}
      className={`flex min-h-32 cursor-pointer flex-col items-center justify-center rounded-md border border-dashed px-6 py-8 text-center text-sm transition-colors focus-within:border-accent hover:border-accent ${over ? 'border-accent bg-raised' : 'border-line'}`}
      onDragOver={(e) => {
        e.preventDefault()
        setOver(true)
      }}
      onDragLeave={() => setOver(false)}
      onDrop={(e) => {
        e.preventDefault()
        setOver(false)
        const file = e.dataTransfer.files[0]
        if (file && !busy) onFile(file)
      }}
    >
      <span>{busy ? 'Checking the file' : label}</span>
      <span className="mt-1 text-xs text-muted">CSV or Excel, up to 2 MB</span>
      <input
        id={id}
        type="file"
        accept={accept}
        className="sr-only"
        disabled={busy}
        onChange={(e) => {
          const file = e.target.files?.[0]
          e.target.value = ''
          if (file) onFile(file)
        }}
      />
    </label>
  )
}

export function Templates({ path }: { path: string }) {
  const { busy, download } = useDownload()
  return (
    <>
      <button className="btn btn-ghost" disabled={busy} onClick={() => download(path + '?format=xlsx')}>Excel template</button>
      <button className="btn btn-ghost" disabled={busy} onClick={() => download(path + '?format=csv')}>CSV template</button>
    </>
  )
}

export function ImportRows({ rows, columns, onRow }: { rows: ImportRow[]; columns: { key: string; header: string }[]; onRow?: (row: ImportRow) => void }) {
  return (
    <Table
      rows={[...rows].sort((a, b) => Number(a.valid) - Number(b.valid) || a.rowNumber - b.rowNumber)}
      rowKey={(r) => String(r.rowNumber)}
      columns={[
        { key: 'n', header: 'Row', cell: (r) => <span className="num text-muted">{r.rowNumber}</span> },
        ...columns.map((c) => ({ key: c.key, header: c.header, cell: (r: ImportRow) => r.data[c.key] || '—' })),
        { key: 'ok', header: 'Check', cell: (r) => r.valid ? <Badge status="VERIFIED">Ready</Badge> : <ul className="text-xs text-bad">{(r.errors ?? []).map((e) => <li key={e.field + e.message}>{e.field.replace(/_/g, ' ')}: {e.message}</li>)}</ul> },
        ...(onRow ? [{ key: 'fix', header: '', align: 'right' as const, cell: (r: ImportRow) => <button className="btn btn-ghost" onClick={() => onRow(r)} aria-label={`Edit row ${r.rowNumber}`}>Edit</button> }] : []),
      ]}
    />
  )
}
