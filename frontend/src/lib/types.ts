export type Ref = { id: string; name: string }
export type Violation = { field: string; message: string }

export type AttendanceRecord = { id: string; employeeId: string; employeeName: string; workDate: string; status: string; clockInAt?: string; clockOutAt?: string; workedMinutes: number; overtimeMinutes: number; source: string; leaveRequestId?: string; note?: string; timezone: string; version: number }
export type AttendanceDay = { date: string; scheduled: boolean; workingDay: boolean; holiday?: string; employed: boolean; expectedMinutes: number; record?: AttendanceRecord }
export type AttendanceMonth = { employeeId: string; employeeName: string; month: string; scheduleName?: string; timezone: string; days: AttendanceDay[]; totals: Record<string, number> }
export type Correction = { id: string; employeeId: string; employeeName: string; workDate: string; requestedStatus: string; requestedClockInAt?: string; requestedClockOutAt?: string; reason: string; status: string; approverName?: string; decisionComment?: string; decidedAt?: string; createdAt: string; timezone: string; version: number }
export type ImportRow = { rowNumber: number; data: Record<string, string>; errors: Violation[]; valid: boolean }
export type AttendanceImport = { receivedCount: number; validCount: number; invalidCount: number; appliedCount?: number; rows: ImportRow[] }

export type LeavePolicy = { id: string; leaveTypeId: string; versionNo: number; effectiveFrom: string; effectiveTo?: string; entitlementDays?: string; accrual: string; carryForwardMax?: string; allowNegative: boolean; minServiceDays: number; maxConsecutiveDays?: number; status: string; version: number }
export type LeaveType = { id: string; code: string; name: string; paid: boolean; requiresApproval: boolean; allowHalfDay: boolean; color?: string; status: string; currentPolicy?: LeavePolicy; version: number }
export type LeaveBalance = { leaveTypeId: string; code: string; name: string; paid: boolean; color?: string; year: number; carriedForward: string; adjusted: string; accrued: string; consumed: string; reserved: string; available: string; entitlement?: string; unlimited: boolean }
export type LeaveRequest = { id: string; employeeId: string; employeeName: string; leaveTypeId: string; leaveTypeName: string; color?: string; startDate: string; endDate: string; duration: string; days: string; reason: string; status: string; approverName?: string; decisionComment?: string; cancelReason?: string; createdAt: string; version: number }
export type LeaveQuote = { days: string; leaveDates: string[]; balance: LeaveBalance; balanceAfter: string; allowed: boolean; problems: string[] }
export type LeaveEntry = { id: string; leaveTypeId: string; entryType: string; days: string; reason?: string; createdAt: string }

export type Payslip = { id: string; periodCode: string; periodName: string; employeeId: string; employeeCode: string; employeeName: string; versionNo: number; status: string; currency: string; grossPay: string; totalDeductions: string; netPay: string; publishedAt?: string; version: number }

export type Employee = {
  id: string
  employeeCode: string
  firstName?: string
  lastName?: string
  fullName: string
  email?: string
  phone?: string
  dateOfBirth?: string
  department?: Ref
  designation?: Ref
  location?: Ref
  reportingManager?: Ref
  employmentType?: string
  employmentStatus: string
  hireDate?: string
  terminationDate?: string
  terminationReason?: string
  payrollEligible?: boolean
  addressLine1?: string
  addressLine2?: string
  city?: string
  state?: string
  postalCode?: string
  countryCode?: string
  emergencyContactName?: string
  emergencyContactRelationship?: string
  emergencyContactPhone?: string
  taxIdMasked?: string
  onboardingSource?: string
  hasLogin?: boolean
  directReports?: number
  version?: number
}
export type StatusEvent = { fromStatus?: string; toStatus: string; effectiveDate: string; reason?: string; changedBy?: string; changedAt: string }
export type BankAccount = { id: string; accountHolderName: string; accountNumberMasked: string; bankCode: string; bankName: string; status: string; rejectionReason?: string; createdAt: string }
export type SelfOnboarding = { state: 'NOT_STARTED' | 'SUBMITTED' | 'CHANGES_REQUESTED' | 'COMPLETED'; reviewNote?: string; profile?: Employee; bankAccounts?: BankAccount[] }
export type ImportBatch = { id: string; fileName: string; status: string; receivedCount: number; validCount: number; invalidCount: number; createdCount?: number; skippedCount?: number; expiresAt: string; createdAt: string; version: number; rows?: ImportRow[] }

export type PayLine = { code: string; name: string; kind: string; monthlyAmount: string }
export type Breakdown = { monthlyCtc: string; lines: PayLine[]; grossEarnings: string; deductions: string; employerContributions: string; netPay: string }
export type SalaryAssignment = { id: string; structureName: string; structureVersionNo: number; annualCtc: string; currency: string; effectiveFrom: string; effectiveTo?: string; reason: string; notes?: string; version: number; breakdown?: Breakdown }
export type SalaryComponent = { id: string; code: string; name: string; kind: string; calculationType: string; prorated: boolean; recurring: boolean; taxable: boolean; displayOrder: number; description?: string; status: string; inActiveStructure: boolean; version: number }
export type StructureItem = { componentId: string; componentCode: string; componentName: string; kind: string; calculationType: string; value?: string; baseComponentId?: string; baseComponentCode?: string; sortOrder: number }
export type StructureVersion = { id: string; versionNo: number; effectiveFrom: string; status: string; notes?: string; assignmentCount: number; items: StructureItem[]; version: number }
export type SalaryStructure = { id: string; code: string; name: string; description?: string; isDefault: boolean; status: string; version: number; versions: StructureVersion[] }

export type Period = { id: string; code: string; name: string; periodStart: string; periodEnd: string; cutoffDate: string; paymentDate: string; status: string; latestRunStatus?: string; version: number }
export type Readiness = { eligibleEmployees: number; missingSalary: number; pendingLeave: number; pendingCorrections: number; pendingInputs: number; unverifiedBank: number }
export type PayrollInput = { id: string; employeeId: string; employeeCode: string; employeeName: string; inputType: string; label: string; amount: string; status: string; notes?: string; createdBy: string; updatedBy?: string; version: number }
export type Run = { id: string; periodId: string; periodCode: string; runNumber: number; status: string; calculationVersion: number; currency: string; employeeCount: number; totalGross: string; totalDeductions: string; totalEmployerContributions: string; totalNet: string; blockingExceptionCount: number; openWarningCount: number; createdBy?: string; calculatedBy?: string; submittedBy?: string; calculatedAt?: string; voidReason?: string; version: number }
export type RunResult = { id: string; employeeId: string; employeeCode: string; employeeName: string; department?: string; grossPay: string; totalDeductions: string; employerContributions: string; netPay: string; roundingAdjustment: string; denominatorDays: string; employedDays: string; lopDays: string; payableDays: string }
export type RunException = { id: string; employeeId?: string; employeeName?: string; severity: string; code: string; message: string; status: string; resolutionNote?: string; version: number }
export type RunLine = { lineType: string; componentCode: string; componentName: string; amount: string; formula?: string }
export type RunResultDetail = { summary: RunResult; lines: RunLine[]; exceptions: RunException[] }
export type RunEvent = { action: string; fromStatus?: string; toStatus: string; comment?: string; actorName?: string; calculationVersion: number; createdAt: string }
export type DepartmentTotal = { department: string; headcount: number; gross: string; deductions: string; net: string }

export type Batch = { id: string; runId: string; periodCode: string; status: string; currency: string; totalAmount: string; transactionCount: number; paidAmount: string; paidCount: number; failedCount: number; pendingCount: number; hasBankFile: boolean; createdBy: string; authorizedAt?: string; authorizationComment?: string; createdAt: string; version: number }
export type Payment = { id: string; employeeId: string; employeeCode: string; employeeName: string; attemptNo: number; method: string; amount: string; currency: string; status: string; bankLast4?: string; reference?: string; paidAt?: string; failureReason?: string; latest: boolean; version: number }

export type Announcement = { id: string; title: string; body: string; audienceType: string; departmentId?: string; departmentName?: string; status: string; publishedAt?: string; expiresAt?: string; authorName?: string; read?: boolean; createdAt: string; version: number }

export type ReportDefinition = { code: string; name: string; description: string; audiences: string[]; parameters: string[] }
export type ReportJob = { id: string; name: string; audience: string; format: string; parameters?: Record<string, string>; rowCount?: number; createdAt: string }

export type Membership = { id: string; userId: string; fullName: string; email: string; status: string; roles: string[]; employeeId?: string; employeeCode?: string; employeeName?: string; lastLoginAt?: string; version: number }
export type Invitation = { id: string; email: string; fullName?: string; roleCodes: string[]; purpose: string; status: string; expiresAt: string; invitedBy?: string }
export type IssuedInvitation = { invitation: Invitation; inviteUrl: string }

export type Company = { id: string; displayName: string; legalName: string; currency: string; timezone: string; version: number }
export type PayrollSettings = { id: string; versionNo: number; status: string; effectiveFrom: string; payDayRule: string; payDay?: number; cutoffDayOffset: number; prorationBasis: string; standardMinutesPerDay: number; overtimeEnabled: boolean; overtimeMultiplier: string; overtimeBaseComponentCode: string; netRounding: string; separationOfDuties: boolean; publishPayslipsOn: string; missingAttendancePolicy: string; workingDays: string[]; version: number }
export type PayrollSettingsOverview = { active?: PayrollSettings; draft?: PayrollSettings; history?: PayrollSettings[] }
export type OnboardingStep = { step: string; completed: boolean; requiredForPayroll: boolean; skippable: boolean }
export type Onboarding = { status: string; currentStep: string; payrollReady: boolean; steps: OnboardingStep[]; counts: { departments: number; employees: number; pendingInvitations: number; members: number } }

export type Department = { id: string; code?: string; name: string; description?: string; parentId?: string; parentName?: string; headEmployeeId?: string; headEmployeeName?: string; status: string; employeeCount: number; version: number }
export type Designation = { id: string; code?: string; title: string; description?: string; jobLevelId?: string; jobLevelName?: string; status: string; employeeCount: number; version: number }
export type JobLevel = { id: string; code: string; name: string; rank: number; status: string; designationCount: number; version: number }
export type Location = { id: string; name: string; addressLine1?: string; addressLine2?: string; city?: string; state?: string; postalCode?: string; countryCode?: string; timezone: string; status: string; employeeCount: number; version: number }
export type Holiday = { id: string; date: string; name: string; locationId?: string; locationName?: string }
export type WorkSchedule = { id: string; name: string; timezone: string; workingDays: string[]; expectedMinutes: number; isDefault: boolean; status: string; assignedEmployees: number; version: number }

export type PlatformOverview = { companies: number; byStatus: Record<string, number>; byOnboarding: Record<string, number>; members: number; createdLast30Days: number }
export type PlatformCompany = { id: string; displayName: string; countryCode: string; currency: string; status: string; onboardingStatus: string; createdAt: string; memberCount: number }
export type PlatformEvent = { id: string; companyId?: string; action: string; entityType?: string; occurredAt: string }
export type DataKeyStatus = { currentKeyId: string; configuredKeyIds: string[]; usage: { keyId: string; current: boolean; configured: boolean; bankAccounts: number; taxIds: number }[]; pending: number; unreadable: number }
