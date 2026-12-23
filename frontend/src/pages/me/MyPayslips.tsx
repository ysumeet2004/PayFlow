import { useGet } from '../../lib/hooks'
import { useDownload } from '../../lib/act'
import { date, money } from '../../lib/format'
import type { Payslip } from '../../lib/types'
import { Card, Empty, Loadable, PageHeader, Table } from '../../components/ui'
import { Receipt } from 'lucide-react'

export function MyPayslips() {
  const payslips = useGet<Payslip[]>('/me/payslips')
  const { busy, download } = useDownload()
  return (
    <>
      <PageHeader title="My payslips" subtitle="Every payslip your company has published to you." />
      <Loadable q={payslips}>
        <Card>
          <Table
            rows={payslips.data ?? []}
            rowKey={(p) => p.id}
            empty={<Empty icon={Receipt} title="No payslips yet">Your first one appears here once payroll is published.</Empty>}
            columns={[
              { key: 'period', header: 'Month', cell: (p) => p.periodName },
              { key: 'gross', header: 'Gross', align: 'right', cell: (p) => money(p.grossPay, p.currency) },
              { key: 'ded', header: 'Deductions', align: 'right', cell: (p) => money(p.totalDeductions, p.currency) },
              { key: 'net', header: 'Net pay', align: 'right', cell: (p) => <span className="text-accent">{money(p.netPay, p.currency)}</span> },
              { key: 'at', header: 'Published', cell: (p) => date(p.publishedAt) },
              { key: 'get', header: '', align: 'right', cell: (p) => <button className="btn btn-ghost" disabled={busy} aria-label={`Download payslip for ${p.periodName}`} onClick={() => download(`/me/payslips/${p.id}/download`)}>Download PDF</button> },
            ]}
          />
        </Card>
      </Loadable>
    </>
  )
}
