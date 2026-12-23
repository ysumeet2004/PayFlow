import { useState } from 'react'
import { del, post, put } from '../../lib/api'
import { useAct } from '../../lib/act'
import { useAuth } from '../../lib/auth'
import { useGet } from '../../lib/hooks'
import { date, label, number, shiftMonth, thisMonth } from '../../lib/format'
import type { Breakdown, SalaryComponent, SalaryStructure, StructureVersion } from '../../lib/types'
import { Badge, Card, Empty, ErrorNote, Loadable, Modal, PageHeader, Table, Tabs } from '../../components/ui'
import { FormModal } from '../../components/FormModal'
import { BreakdownTable } from '../../components/Breakdown'
import { Layers, ListPlus } from 'lucide-react'

const calculations = [
  { value: 'FIXED', label: 'Fixed amount' },
  { value: 'PERCENT_OF_CTC', label: 'Percent of total cost' },
  { value: 'PERCENT_OF_COMPONENT', label: 'Percent of another component' },
  { value: 'BALANCING', label: 'Whatever is left' },
]
const kinds = [{ value: 'EARNING', label: 'Earning' }, { value: 'DEDUCTION', label: 'Deduction' }, { value: 'EMPLOYER_CONTRIBUTION', label: 'Paid by the company' }]
const calculationName = (code: string) => calculations.find((c) => c.value === code)?.label ?? label(code)

type DraftItem = { componentId: string; calculationType: string; value: string; baseComponentId: string }

function ItemsEditor({ version, components, onClose }: { version: StructureVersion; components: SalaryComponent[]; onClose: () => void }) {
  const { act, busy } = useAct()
  const [items, setItems] = useState<DraftItem[]>(() => [...version.items].sort((a, b) => a.sortOrder - b.sortOrder).map((i) => ({ componentId: i.componentId, calculationType: i.calculationType, value: i.value ?? '', baseComponentId: i.baseComponentId ?? '' })))
  const change = (index: number, next: Partial<DraftItem>) => setItems(items.map((item, i) => (i === index ? { ...item, ...next } : item)))
  const available = components.filter((c) => c.status === 'ACTIVE' && c.recurring && !items.some((i) => i.componentId === c.id))
  const name = (id: string) => components.find((c) => c.id === id)?.name ?? 'Component'
  const save = () =>
    act(async () => {
      await put(`/salary-structure-versions/${version.id}/items`, {
        version: version.version,
        items: items.map((i, index) => ({ componentId: i.componentId, calculationType: i.calculationType, value: i.calculationType === 'BALANCING' ? null : i.value, baseComponentId: i.calculationType === 'PERCENT_OF_COMPONENT' ? i.baseComponentId || null : null, sortOrder: (index + 1) * 10 })),
      })
      onClose()
    }, 'Components saved')
  return (
    <Modal title={`Components of version ${version.versionNo}`} open onClose={onClose} wide>
      <ul className="space-y-3">
        {items.map((item, index) => (
          <li key={item.componentId} className="grid items-end gap-3 rounded-sm bg-raised p-3 sm:grid-cols-[1fr_1.3fr_1fr_auto]">
            <div className="self-center text-sm">{name(item.componentId)}<span className="block text-xs text-muted">{label(components.find((c) => c.id === item.componentId)?.kind)}</span></div>
            <label className="text-xs text-muted">How
              <select className="field mt-1" value={item.calculationType} onChange={(e) => change(index, { calculationType: e.target.value })}>{calculations.map((c) => <option key={c.value} value={c.value}>{c.label}</option>)}</select>
            </label>
            <div className="space-y-2">
              {item.calculationType !== 'BALANCING' && <label className="block text-xs text-muted">{item.calculationType === 'FIXED' ? 'Amount a month' : 'Percent'}<input className="field mt-1" inputMode="decimal" value={item.value} onChange={(e) => change(index, { value: e.target.value })} /></label>}
              {item.calculationType === 'PERCENT_OF_COMPONENT' && <label className="block text-xs text-muted">Of<select className="field mt-1" value={item.baseComponentId} onChange={(e) => change(index, { baseComponentId: e.target.value })}><option value="">Choose</option>{items.filter((o) => o.componentId !== item.componentId).map((o) => <option key={o.componentId} value={o.componentId}>{name(o.componentId)}</option>)}</select></label>}
            </div>
            <button className="btn btn-danger" onClick={() => setItems(items.filter((_, i) => i !== index))} aria-label={`Remove ${name(item.componentId)}`}>Remove</button>
          </li>
        ))}
      </ul>
      <div className="mt-5 flex flex-wrap items-end justify-between gap-4">
        <label className="text-xs text-muted">Add a component
          <select className="field mt-1 min-w-56" value="" onChange={(e) => { const c = components.find((x) => x.id === e.target.value); if (c) setItems([...items, { componentId: c.id, calculationType: c.calculationType, value: '', baseComponentId: '' }]) }}>
            <option value="">Choose</option>
            {available.map((c) => <option key={c.id} value={c.id}>{c.name}</option>)}
          </select>
        </label>
        <button className="btn btn-primary" disabled={busy || !items.length} onClick={save}>{busy ? 'Saving' : 'Save components'}</button>
      </div>
    </Modal>
  )
}

function Preview({ version, currency, onClose }: { version: StructureVersion; currency: string; onClose: () => void }) {
  const [ctc, setCtc] = useState('1200000')
  const [result, setResult] = useState<Breakdown | null>(null)
  const [error, setError] = useState<unknown>(null)
  return (
    <Modal title="Try it with a salary" open onClose={onClose}>
      <form
        className="mb-5 flex items-end gap-3"
        onSubmit={async (e) => {
          e.preventDefault()
          setError(null)
          try {
            setResult(await post<Breakdown>(`/salary-structure-versions/${version.id}/preview`, { annualCtc: ctc }))
          } catch (err) {
            setResult(null)
            setError(err)
          }
        }}
      >
        <label className="flex-1 text-sm">Annual cost to company<input className="field mt-1.5" inputMode="decimal" required value={ctc} onChange={(e) => setCtc(e.target.value)} /></label>
        <button className="btn btn-primary">Work it out</button>
      </form>
      <ErrorNote error={error} />
      {result && <BreakdownTable value={result} currency={currency} />}
    </Modal>
  )
}

function Structures({ components }: { components: SalaryComponent[] }) {
  const { has, me } = useAuth()
  const manage = has('salary:manage')
  const { act, busy } = useAct()
  const structures = useGet<SalaryStructure[]>('/salary-structures')
  const [dialog, setDialog] = useState<{ kind: 'new' } | { kind: 'draft'; structure: SalaryStructure } | { kind: 'items' | 'preview'; version: StructureVersion } | null>(null)
  const nextMonth = shiftMonth(thisMonth(), 1) + '-01'
  return (
    <>
      {manage && <div className="mb-4 flex justify-end"><button className="btn btn-primary" onClick={() => setDialog({ kind: 'new' })}>Add structure</button></div>}
      <Loadable q={structures}>
        <div className="space-y-6">
          {!structures.data?.length && <Empty icon={Layers} title="No salary structures yet">A structure splits a salary into basic, allowances and deductions. People need one before they can be paid.</Empty>}
          {structures.data?.map((s) => {
            const versions = [...s.versions].sort((a, b) => b.versionNo - a.versionNo)
            return (
              <Card
                key={s.id}
                title={s.name}
                action={
                  <div className="flex flex-wrap items-center gap-2">
                    {s.isDefault && <Badge status="ACTIVE">Company default</Badge>}
                    {manage && !s.isDefault && versions.some((v) => v.status === 'ACTIVE') && <button className="btn btn-ghost" disabled={busy} onClick={() => act(() => post(`/salary-structures/${s.id}/make-default`, { version: s.version }), 'Default changed')}>Make default</button>}
                    {manage && !versions.some((v) => v.status === 'DRAFT') && <button className="btn btn-ghost" onClick={() => setDialog({ kind: 'draft', structure: s })}>Draft new version</button>}
                  </div>
                }
              >
                {s.description && <p className="mb-4 text-sm text-muted">{s.description}</p>}
                <ul className="space-y-6">
                  {versions.map((v) => (
                    <li key={v.id}>
                      <div className="mb-2 flex flex-wrap items-center justify-between gap-3">
                        <span className="flex items-center gap-3 text-sm">Version {v.versionNo}, from {date(v.effectiveFrom)}<Badge status={v.status} /><span className="text-xs text-muted">{v.assignmentCount} salaries</span></span>
                        <div className="flex gap-2">
                          {v.items.length > 0 && <button className="btn btn-ghost" onClick={() => setDialog({ kind: 'preview', version: v })}>Try it</button>}
                          {manage && v.status === 'DRAFT' && (
                            <>
                              <button className="btn btn-danger" disabled={busy} onClick={() => act(() => del(`/salary-structure-versions/${v.id}?version=${v.version}`), 'Draft discarded')}>Discard</button>
                              <button className="btn btn-ghost" onClick={() => setDialog({ kind: 'items', version: v })}>Edit components</button>
                              <button className="btn btn-primary" disabled={busy} onClick={() => act(() => post(`/salary-structure-versions/${v.id}/activate`, { version: v.version }), 'Version activated')}>Activate</button>
                            </>
                          )}
                        </div>
                      </div>
                      {v.status !== 'RETIRED' && (
                        <Table
                          rows={[...v.items].sort((a, b) => a.sortOrder - b.sortOrder)}
                          rowKey={(i) => i.componentId}
                          empty={<Empty icon={ListPlus} compact title="No components yet" />}
                          columns={[
                            { key: 'c', header: 'Component', cell: (i) => i.componentName },
                            { key: 'k', header: 'Kind', cell: (i) => kinds.find((k) => k.value === i.kind)?.label },
                            { key: 'h', header: 'Calculated as', align: 'right', cell: (i) => i.calculationType === 'BALANCING' ? calculationName(i.calculationType) : i.calculationType === 'FIXED' ? `${number(i.value, 2)} a month` : `${number(i.value, 2)}% of ${i.calculationType === 'PERCENT_OF_CTC' ? 'total cost' : (v.items.find((o) => o.componentId === i.baseComponentId)?.componentName ?? i.baseComponentCode)}` },
                          ]}
                        />
                      )}
                    </li>
                  ))}
                </ul>
              </Card>
            )
          })}
        </div>
      </Loadable>
      {dialog?.kind === 'new' && <FormModal title="Add a salary structure" fields={[{ name: 'name', label: 'Name', required: true, maxLength: 80 }, { name: 'code', label: 'Code', required: true, maxLength: 30 }, { name: 'effectiveFrom', label: 'Starts on', type: 'date', required: true, hint: 'The first of a month' }, { name: 'description', label: 'Description', type: 'textarea', maxLength: 300 }]} initial={{ effectiveFrom: nextMonth }} done="Structure added as a draft" onClose={() => setDialog(null)} onSubmit={(p) => post('/salary-structures', p)} />}
      {dialog?.kind === 'draft' && <FormModal title={`New version of ${dialog.structure.name}`} intro="Salaries already set keep the version they were given." fields={[{ name: 'effectiveFrom', label: 'Starts on', type: 'date', required: true, hint: 'The first of a month' }, { name: 'notes', label: 'Notes', type: 'textarea', maxLength: 300 }]} initial={{ effectiveFrom: nextMonth }} submitLabel="Create draft" done="Draft created" onClose={() => setDialog(null)} onSubmit={(p) => post(`/salary-structures/${dialog.structure.id}/versions`, p)} />}
      {dialog?.kind === 'items' && <ItemsEditor version={dialog.version} components={components} onClose={() => setDialog(null)} />}
      {dialog?.kind === 'preview' && <Preview version={dialog.version} currency={me?.activeCompany?.currency ?? 'INR'} onClose={() => setDialog(null)} />}
    </>
  )
}

function Components({ rows }: { rows: SalaryComponent[] }) {
  const manage = useAuth().has('salary:manage')
  const { act, busy } = useAct()
  const [editing, setEditing] = useState<SalaryComponent | 'new' | null>(null)
  return (
    <Card title="Salary components" action={manage && <button className="btn btn-primary" onClick={() => setEditing('new')}>Add component</button>}>
      <Table
        rows={rows}
        rowKey={(c) => c.id}
        columns={[
          { key: 'n', header: 'Name', cell: (c) => <>{c.name}<span className="block text-xs text-muted">{c.code}</span></> },
          { key: 'k', header: 'Kind', cell: (c) => kinds.find((k) => k.value === c.kind)?.label },
          { key: 'c', header: 'Calculated as', cell: (c) => calculationName(c.calculationType) },
          { key: 'f', header: 'Rules', cell: (c) => [c.prorated && 'Reduced for unpaid days', c.taxable && 'Taxable'].filter(Boolean).join(', ') || '—' },
          { key: 's', header: 'Status', cell: (c) => <Badge status={c.status} /> },
          {
            key: 'act',
            header: '',
            align: 'right',
            cell: (c) => manage && (
              <div className="flex justify-end gap-2">
                <button className="btn btn-ghost" onClick={() => setEditing(c)}>Edit</button>
                {c.status !== 'ACTIVE' ? <button className="btn btn-ghost" disabled={busy} onClick={() => act(() => post(`/salary-components/${c.id}/restore`, { version: c.version }), 'Component restored')}>Restore</button> : !c.inActiveStructure && <button className="btn btn-ghost" disabled={busy} onClick={() => act(() => post(`/salary-components/${c.id}/archive`, { version: c.version }), 'Component archived')}>Archive</button>}
              </div>
            ),
          },
        ]}
      />
      {editing && (
        <FormModal
          title={editing === 'new' ? 'Add a component' : `Edit ${editing.name}`}
          intro={editing !== 'new' && editing.inActiveStructure ? 'This is in use, so its kind and calculation cannot change.' : undefined}
          fields={[
            { name: 'name', label: 'Name', required: true, maxLength: 80 },
            ...(editing === 'new' ? [{ name: 'code', label: 'Code', required: true, maxLength: 20 }] : []),
            { name: 'kind', label: 'Kind', type: 'select', required: true, options: kinds },
            { name: 'calculationType', label: 'Calculated as', type: 'select', required: true, options: calculations },
            { name: 'displayOrder', label: 'Order on the payslip', type: 'int', min: 1, max: 1000 },
            { name: 'description', label: 'Description', type: 'textarea', maxLength: 300 },
            { name: 'prorated', label: 'Reduce for unpaid days', type: 'checkbox' },
            { name: 'recurring', label: 'Paid every month', type: 'checkbox' },
            { name: 'taxable', label: 'Taxable', type: 'checkbox', hint: 'For information only. PayFlow does not calculate tax.' },
          ]}
          initial={editing === 'new' ? { kind: 'EARNING', calculationType: 'FIXED', prorated: true, recurring: true, taxable: true, displayOrder: 100 } : editing}
          done="Component saved"
          onClose={() => setEditing(null)}
          onSubmit={(p) => editing === 'new' ? post('/salary-components', p) : put('/salary-components/' + editing.id, { ...p, code: editing.code, version: editing.version })}
        />
      )}
    </Card>
  )
}

export function Compensation() {
  const [tab, setTab] = useState<'structures' | 'components'>('structures')
  const components = useGet<SalaryComponent[]>('/salary-components?includeArchived=true')
  return (
    <>
      <PageHeader title="Compensation" subtitle="How a yearly cost becomes a monthly payslip. Set each person's salary on their own page." />
      <Tabs tabs={[{ id: 'structures', label: 'Structures' }, { id: 'components', label: 'Components' }]} value={tab} onChange={setTab} />
      <Loadable q={components}>{tab === 'structures' ? <Structures components={components.data ?? []} /> : <Components rows={components.data ?? []} />}</Loadable>
    </>
  )
}

