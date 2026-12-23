import { useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router'
import { post, upload } from '../../lib/api'
import { useAct, useDownload, useToast } from '../../lib/act'
import { useAuth } from '../../lib/auth'
import { useGet } from '../../lib/hooks'
import { date, dateTime, label, money, today } from '../../lib/format'
import type { Batch, Payment, Run } from '../../lib/types'
import { Badge, Card, Empty, ErrorNote, Loadable, Modal, PageHeader, Stat, Table } from '../../components/ui'
import { FormModal, options } from '../../components/FormModal'
import { Upload } from '../../components/Upload'
import { Banknote } from 'lucide-react'

const methods = options('BANK_TRANSFER', 'CASH', 'CHEQUE', 'OTHER')
const settling = ['AUTHORIZED', 'PROCESSING', 'PARTIALLY_FAILED']

function NewBatch({ runs, onClose }: { runs: Run[]; onClose: () => void }) {
  const navigate = useNavigate()
  const [key] = useState(() => crypto.randomUUID())
  return (
    <FormModal
      title="Pay a payroll"
      intro="This drafts the payments. Nothing is sent until someone authorizes the batch."
      fields={[
        { name: 'runId', label: 'Payroll', type: 'select', required: true, wide: true, options: runs.map((r) => ({ value: r.id, label: `${r.periodCode}, ${money(r.totalNet, r.currency)} for ${r.employeeCount} people` })) },
        { name: 'method', label: 'Pay by', type: 'select', required: true, wide: true, options: methods },
      ]}
      initial={{ runId: runs[0]?.id, method: 'BANK_TRANSFER' }}
      submitLabel="Draft payments"
      done="Payments drafted"
      onClose={onClose}
      onSubmit={async (p) => navigate('/app/payments/' + (await post<Batch>(`/payroll-runs/${p.runId}/payment-batches`, { idempotencyKey: key, method: p.method })).id)}
    />
  )
}

export function Payments() {
  const { has } = useAuth()
  const navigate = useNavigate()
  const batches = useGet<Batch[]>('/payment-batches')
  const runs = useGet<Run[]>(has('payroll_run:read') && '/payroll-runs')
  const [open, setOpen] = useState(false)
  const covered = new Set(batches.data?.filter((b) => b.status !== 'CANCELLED').map((b) => b.runId))
  const unpaid = batches.data ? (runs.data ?? []).filter((r) => r.status === 'FINALIZED' && !covered.has(r.id)) : []
  return (
    <>
      <PageHeader title="Payments" subtitle="Salary payments made from finalized payroll." actions={has('payment:manage') && unpaid.length > 0 && <button className="btn btn-primary" onClick={() => setOpen(true)}>Pay a payroll</button>} />
      <Card>
        <Loadable q={batches}>
          <Table
            rows={batches.data ?? []}
            rowKey={(b) => b.id}
            onRow={(b) => navigate('/app/payments/' + b.id)}
            empty={<Empty icon={Banknote} title="No payments yet">{unpaid.length ? 'A finalized payroll is ready to be paid.' : 'They start here once a payroll is finalized.'}</Empty>}
            columns={[
              { key: 'month', header: 'Payroll', cell: (b) => <>{b.periodCode}<span className="block text-xs text-muted">{dateTime(b.createdAt)}</span></> },
              { key: 'n', header: 'Payments', align: 'right', cell: (b) => b.transactionCount },
              { key: 'total', header: 'Total', align: 'right', cell: (b) => money(b.totalAmount, b.currency) },
              { key: 'paid', header: 'Paid', align: 'right', cell: (b) => money(b.paidAmount, b.currency) },
              { key: 'fail', header: 'Failed', align: 'right', cell: (b) => <span className={b.failedCount ? 'text-bad' : undefined}>{b.failedCount}</span> },
              { key: 'status', header: 'Status', cell: (b) => <Badge status={b.status} /> },
            ]}
          />
        </Loadable>
      </Card>
      {open && <NewBatch runs={unpaid} onClose={() => setOpen(false)} />}
    </>
  )
}

export function BatchPage() {
  const { id = '' } = useParams()
  const { has, me } = useAuth()
  const { act, busy } = useAct()
  const toast = useToast()
  const { busy: downloading, download } = useDownload()
  const batch = useGet<Batch>('/payment-batches/' + id)
  const payments = useGet<Payment[]>(`/payment-batches/${id}/transactions`)
  const [dialog, setDialog] = useState<'authorize' | 'cancel' | 'reconcile' | { kind: 'outcome' | 'retry'; payment: Payment } | null>(null)
  const [problem, setProblem] = useState<unknown>(null)
  const b = batch.data
  const manage = has('payment:manage')
  const self = me?.activeCompany?.employeeId
  const one = dialog && typeof dialog === 'object' ? dialog : null
  return (
    <>
      <Link to="/app/payments" className="mb-4 inline-block text-sm text-muted hover:text-ink">Back to payments</Link>
      <Loadable q={batch}>
        {b && (
          <>
            <PageHeader
              title={`Payments for ${b.periodCode}`}
              subtitle={<span className="flex flex-wrap items-center gap-3"><Badge status={b.status} />{b.authorizedAt && `Authorized ${dateTime(b.authorizedAt)}`}{b.authorizationComment && `: ${b.authorizationComment}`}</span>}
              actions={
                manage && (
                  <>
                    {b.status === 'DRAFT' && <><button className="btn btn-danger" onClick={() => setDialog('cancel')}>Cancel batch</button><button className="btn btn-primary" onClick={() => setDialog('authorize')}>Authorize</button></>}
                    {b.hasBankFile && <button className="btn btn-ghost" disabled={downloading} onClick={() => download(`/payment-batches/${b.id}/bank-file`)}>Download bank file</button>}
                    {settling.includes(b.status) && b.pendingCount > 0 && <button className="btn btn-primary" onClick={() => { setProblem(null); setDialog('reconcile') }}>Upload bank results</button>}
                  </>
                )
              }
            />
            <div className="mb-6 grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
              <Stat label="Total" value={money(b.totalAmount, b.currency)} hint={`${b.transactionCount} payments`} />
              <Stat label="Paid" value={money(b.paidAmount, b.currency)} hint={`${b.paidCount} payments`} tone={b.paidCount ? 'good' : undefined} />
              <Stat label="Waiting" value={b.pendingCount} />
              <Stat label="Failed" value={b.failedCount} tone={b.failedCount ? 'bad' : undefined} />
            </div>
            <Card>
              <Loadable q={payments}>
                <Table
                  rows={payments.data ?? []}
                  rowKey={(t) => t.id}
                  columns={[
                    { key: 'who', header: 'Person', cell: (t) => <>{t.employeeName}<span className="block text-xs text-muted">{t.employeeCode}{t.attemptNo > 1 && `, attempt ${t.attemptNo}`}</span></> },
                    { key: 'how', header: 'Method', cell: (t) => <>{label(t.method)}{t.bankLast4 && <span className="num block text-xs text-muted">ending {t.bankLast4}</span>}</> },
                    { key: 'amt', header: 'Amount', align: 'right', cell: (t) => money(t.amount, t.currency) },
                    { key: 'status', header: 'Status', cell: (t) => <><Badge status={t.status} />{t.failureReason && <span className="mt-1 block text-xs text-bad">{/^[A-Z_]+$/.test(t.failureReason) ? label(t.failureReason) : t.failureReason}</span>}</> },
                    { key: 'ref', header: 'Reference', cell: (t) => <>{t.reference ?? '—'}{t.paidAt && <span className="block text-xs text-muted">{date(t.paidAt)}</span>}</> },
                    {
                      key: 'act',
                      header: '',
                      align: 'right',
                      cell: (t) => {
                        if (!manage || t.employeeId === self || !t.latest) return null
                        if (['PENDING', 'PROCESSING'].includes(t.status) && settling.includes(b.status)) return <button className="btn btn-ghost" onClick={() => setDialog({ kind: 'outcome', payment: t })}>Record result</button>
                        if (t.status === 'FAILED' && settling.includes(b.status)) return <button className="btn btn-ghost" onClick={() => setDialog({ kind: 'retry', payment: t })}>Try again</button>
                        return null
                      },
                    },
                  ]}
                />
              </Loadable>
            </Card>
            {dialog === 'authorize' && <FormModal title="Authorize these payments?" intro={`${money(b.totalAmount, b.currency)} across ${b.transactionCount} payments. You can download the bank file afterwards.`} fields={[{ name: 'comment', label: 'Comment', type: 'textarea' }]} submitLabel="Authorize" done="Payments authorized" onClose={() => setDialog(null)} onSubmit={(p) => post(`/payment-batches/${b.id}/authorize`, { ...p, version: b.version })} />}
            {dialog === 'cancel' && <FormModal title="Cancel this batch?" intro="You can draft a new one for the same payroll." fields={[{ name: 'reason', label: 'Reason', type: 'textarea', required: true }]} submitLabel="Cancel batch" danger done="Batch cancelled" onClose={() => setDialog(null)} onSubmit={(p) => post(`/payment-batches/${b.id}/cancel`, { ...p, version: b.version })} />}
            {dialog === 'reconcile' && (
              <Modal title="Upload bank results" open onClose={() => setDialog(null)}>
                <p className="mb-4 text-sm text-muted">Columns: transaction_id, status, reference, paid_date, failure_reason. If any row is wrong, nothing is applied.</p>
                <ErrorNote error={problem} />
                <Upload label="Drop the results file here or choose one" busy={busy} onFile={(file) => act(async () => {
                  setProblem(null)
                  try {
                    await upload(`/payment-batches/${b.id}/reconcile`, file)
                    setDialog(null)
                    toast('Results applied')
                  } catch (error) {
                    setProblem(error)
                  }
                })} />
              </Modal>
            )}
            {one?.kind === 'outcome' && (
              <FormModal
                title={`Result for ${one.payment.employeeName}`}
                fields={[
                  { name: 'status', label: 'Result', type: 'select', required: true, wide: true, options: options('PAID', 'FAILED', ...(one.payment.status === 'PENDING' ? ['PROCESSING'] : [])) },
                  { name: 'reference', label: 'Reference', required: ['BANK_TRANSFER', 'CHEQUE'].includes(one.payment.method), show: (v) => v.status === 'PAID' },
                  { name: 'paidOn', label: 'Paid on', type: 'date', required: true, max: today(), show: (v) => v.status === 'PAID' },
                  { name: 'failureReason', label: 'What went wrong', type: 'textarea', required: true, show: (v) => v.status === 'FAILED' },
                ]}
                initial={{ status: 'PAID', paidOn: today() }}
                submitLabel="Save result"
                done="Result saved"
                onClose={() => setDialog(null)}
                onSubmit={(p) => post(`/payments/${one.payment.id}/outcome`, { ...p, version: one.payment.version })}
              />
            )}
            {one?.kind === 'retry' && <FormModal title={`Pay ${one.payment.employeeName} again`} intro="The failed attempt stays on record." fields={[{ name: 'method', label: 'Pay by', type: 'select', required: true, wide: true, options: methods, hint: 'A bank transfer needs a verified account' }]} initial={{ method: one.payment.method }} submitLabel="Try again" done="New attempt added" onClose={() => setDialog(null)} onSubmit={(p) => post(`/payments/${one.payment.id}/retry`, { ...p, version: one.payment.version })} />}
          </>
        )}
      </Loadable>
    </>
  )
}
