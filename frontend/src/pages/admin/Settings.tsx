import { useState } from 'react'
import { Link } from 'react-router'
import { useAuth } from '../../lib/auth'
import { PageHeader, Tabs } from '../../components/ui'
import { CompanyDetails, PayrollRules } from './CompanyForms'
import { Members } from './Members'

export function Settings() {
  const { me, has, hasAny } = useAuth()
  const tabs = [
    ...(has('company:read') ? [{ id: 'company' as const, label: 'Company' }] : []),
    ...(hasAny('payroll_settings:read', 'payroll_settings:manage') ? [{ id: 'payroll' as const, label: 'Payroll settings' }] : []),
    ...(hasAny('membership:read', 'membership:manage') ? [{ id: 'members' as const, label: 'Members and roles' }] : []),
  ]
  const [tab, setTab] = useState(tabs[0]?.id)
  const unfinished = has('company:update') && me?.activeCompany?.onboardingStatus !== 'COMPLETED'
  return (
    <>
      <PageHeader title="Company settings" actions={unfinished && <Link className="btn btn-primary" to="/app/setup">Finish setup</Link>} />
      <Tabs tabs={tabs} value={tab} onChange={setTab} />
      {tab === 'company' && <CompanyDetails />}
      {tab === 'payroll' && <PayrollRules />}
      {tab === 'members' && <Members />}
    </>
  )
}
