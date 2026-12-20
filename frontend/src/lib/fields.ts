import type { FieldDef } from '../components/FormModal'

export const contactFields: FieldDef[] = [
  { name: 'phone', label: 'Phone', type: 'tel' },
  { name: 'addressLine1', label: 'Address', maxLength: 200 },
  { name: 'addressLine2', label: 'Address line 2', maxLength: 200 },
  { name: 'city', label: 'City', maxLength: 100 },
  { name: 'state', label: 'State', maxLength: 100 },
  { name: 'postalCode', label: 'Postal code', maxLength: 20 },
  { name: 'countryCode', label: 'Country code', maxLength: 2, hint: 'Two capital letters, such as IN' },
  { name: 'emergencyContactName', label: 'Emergency contact', maxLength: 120 },
  { name: 'emergencyContactRelationship', label: 'Relationship', maxLength: 60 },
  { name: 'emergencyContactPhone', label: 'Emergency phone', type: 'tel' },
]

export const bankFields: FieldDef[] = [
  { name: 'accountHolderName', label: 'Account holder', required: true, maxLength: 120 },
  { name: 'accountNumber', label: 'Account number', required: true, maxLength: 34 },
  { name: 'bankCode', label: 'IFSC, routing or SWIFT code', required: true, maxLength: 15 },
  { name: 'bankName', label: 'Bank', required: true, maxLength: 120 },
]

export const weekdayOptions = ['MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY', 'SATURDAY', 'SUNDAY'].map((value) => ({ value, label: value.slice(0, 1) + value.slice(1, 3).toLowerCase() }))

export const timezoneOptions = [...new Set(['Asia/Kolkata', 'UTC', ...Intl.supportedValuesOf('timeZone').filter((z) => z !== 'Asia/Calcutta')])].map((value) => ({ value, label: value.replace(/_/g, ' ') }))
