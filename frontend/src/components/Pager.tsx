import type { PageMeta } from '../lib/api'

export function Pager({ meta, onPage }: { meta?: PageMeta; onPage: (page: number) => void }) {
  if (!meta || meta.totalPages <= 1) return null
  return (
    <div className="mt-4 flex items-center justify-between gap-4 text-sm text-muted">
      <span className="num">{meta.page * meta.size + 1} – {Math.min((meta.page + 1) * meta.size, meta.totalElements)} of {meta.totalElements}</span>
      <div className="flex gap-2">
        <button className="btn btn-ghost" disabled={meta.page === 0} onClick={() => onPage(meta.page - 1)}>Previous</button>
        <button className="btn btn-ghost" disabled={meta.page + 1 >= meta.totalPages} onClick={() => onPage(meta.page + 1)}>Next</button>
      </div>
    </div>
  )
}
