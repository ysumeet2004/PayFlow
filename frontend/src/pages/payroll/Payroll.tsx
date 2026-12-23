import { useState } from 'react'
import { Link, useNavigate } from 'react-router'
import { post } from '../../lib/api'
import { useAuth } from '../../lib/auth'
import { useGet } from '../../lib/hooks'
import { date, shiftMonth, thisMonth } from '../../lib/format'
import type { Period } from '../../lib/types'
import { Badge, Card, Empty, Loadable, PageHeader, Table } from '../../components/ui'
import { FormModal } from '../../components/FormModal'
import { CalendarClock } from 'lucide-react'

export function Payroll() {
  const { has } = useAuth()
  const navigate = useNavigate()
  const periods = useGet<Period[]>('/payroll-periods')
  const [open, setOpen] = useState(false)
  const latest = periods.data?.map((p) => p.code).sort().at(-1)
  return (
    <>
      <PageHeader title="Payroll" subtitle="One period for each month. Open a month to check it, calculate it and send it for approval." actions={has('payroll_period:manage') && <button className="btn btn-primary" onClick={() => setOpen(true)}>Open a month</button>} />
      <Card>
        <Loadable q={periods}>
          <Table
            rows={periods.data ?? []}
            rowKey={(p) => p.id}
            onRow={(p) => navigate('/app/payroll/' + p.id)}
            empty={<Empty icon={CalendarClock} title="No payroll months yet">Payroll settings need to be active first. Check them in <Link className="text-accent hover:underline" to="/app/settings">company settings</Link>.</Empty>}
            columns={[
              { key: 'name', header: 'Month', cell: (p) => p.name },
              { key: 'cut', header: 'Attendance up to', cell: (p) => date(p.cutoffDate) },
              { key: 'pay', header: 'Pay date', cell: (p) => date(p.paymentDate) },
              { key: 'status', header: 'Period', cell: (p) => <Badge status={p.status} /> },
              { key: 'run', header: 'Run', cell: (p) => p.latestRunStatus ? <Badge status={p.latestRunStatus} /> : <span className="text-muted">Not started</span> },
            ]}
          />
        </Loadable>
      </Card>
      {open && (
        <FormModal
          title="Open a payroll month"
          fields={[{ name: 'code', label: 'Month', type: 'month', required: true }, { name: 'paymentDate', label: 'Pay date', type: 'date', hint: 'Leave blank to follow your payroll settings' }]}
          initial={{ code: latest ? shiftMonth(latest, 1) : thisMonth() }}
          submitLabel="Open month"
          done="Month opened"
          onClose={() => setOpen(false)}
          onSubmit={async (p) => navigate('/app/payroll/' + (await post<Period>('/payroll-periods', p)).id)}
        />
      )}
    </>
  )
}
