import { post, put } from '../../lib/api'
import { useEmployeeOptions, useOrgOptions } from '../../lib/hooks'
import { contactFields } from '../../lib/fields'
import { today } from '../../lib/format'
import type { Employee } from '../../lib/types'
import { FormModal, options, type FieldDef } from '../../components/FormModal'

export function useJobFields(selfId?: string): FieldDef[] {
  const org = useOrgOptions()
  const managers = useEmployeeOptions().filter((m) => m.value !== selfId)
  return [
    { name: 'employmentType', label: 'Employment', type: 'select', required: true, options: options('FULL_TIME', 'PART_TIME', 'CONTRACT', 'INTERN') },
    { name: 'hireDate', label: 'Joining date', type: 'date', required: true },
    { name: 'departmentId', label: 'Department', type: 'select', options: org.departments },
    { name: 'designationId', label: 'Designation', type: 'select', options: org.designations },
    { name: 'locationId', label: 'Location', type: 'select', options: org.locations },
    { name: 'reportingManagerId', label: 'Reports to', type: 'select', options: managers },
  ]
}

export function jobValues(employee: Employee) {
  return {
    ...employee,
    departmentId: employee.department?.id,
    designationId: employee.designation?.id,
    locationId: employee.location?.id,
    reportingManagerId: employee.reportingManager?.id,
  }
}

export function EmployeeForm({ employee, onClose, onSaved }: { employee?: Employee; onClose: () => void; onSaved?: (e: Employee) => void }) {
  const job = useJobFields(employee?.id)
  const fields: FieldDef[] = [
    { name: 'firstName', label: 'First name', required: true, maxLength: 50 },
    { name: 'lastName', label: 'Last name', required: true, maxLength: 50 },
    { name: 'email', label: 'Work email', type: 'email', required: true },
    ...(employee ? [] : [{ name: 'employeeCode', label: 'Employee code', maxLength: 20, hint: 'Leave blank to number automatically' }]),
    ...job,
    { name: 'dateOfBirth', label: 'Date of birth', type: 'date', max: today() },
    { name: 'taxId', label: 'Tax ID', maxLength: 20, hint: employee?.taxIdMasked ? `On file: ${employee.taxIdMasked}. Leave blank to keep it.` : 'Stored encrypted' },
    { name: 'payrollEligible', label: 'Include in payroll', type: 'checkbox' },
    ...contactFields,
  ]
  return (
    <FormModal
      title={employee ? `Edit ${employee.fullName}` : 'Add a person'}
      wide
      fields={fields}
      initial={employee ? jobValues(employee) : { employmentType: 'FULL_TIME', hireDate: today(), payrollEligible: true }}
      submitLabel={employee ? 'Save changes' : 'Add person'}
      done={employee ? 'Changes saved' : 'Person added'}
      onClose={onClose}
      onSubmit={async (p) => {
        const saved = employee ? await put<Employee>('/employees/' + employee.id, { ...p, employeeCode: employee.employeeCode, version: employee.version }) : await post<Employee>('/employees', p)
        onSaved?.(saved)
      }}
    />
  )
}
