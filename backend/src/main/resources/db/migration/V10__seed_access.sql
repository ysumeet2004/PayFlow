insert into payflow.roles (code, name, description, sort_order) values
    ('COMPANY_ADMIN', 'Company Admin', 'Company settings, payroll settings, memberships, onboarding and audit; read-only on workforce and payroll.', 1),
    ('HR', 'HR', 'Employees, organization structure, attendance, leave policies and HR reports.', 2),
    ('PAYROLL_ADMIN', 'Payroll Admin', 'Compensation, payroll periods, payroll runs, payslips and payroll reports.', 3),
    ('FINANCE', 'Finance', 'Payroll approval, payment batches and finance reports.', 4),
    ('MANAGER', 'Manager', 'Reporting-line team view and approvals for leave and attendance corrections.', 5),
    ('EMPLOYEE', 'Employee', 'Self-service profile, attendance, leave, payslips and notifications.', 6);

insert into payflow.permissions (code, module, description) values
    ('company:read', 'tenancy', 'View company profile'),
    ('company:update', 'tenancy', 'Update company profile and onboarding'),
    ('payroll_settings:read', 'payroll', 'View payroll settings'),
    ('payroll_settings:manage', 'payroll', 'Draft, validate and activate payroll settings'),
    ('membership:read', 'access', 'View company users and roles'),
    ('membership:manage', 'access', 'Invite users, change roles, suspend memberships'),
    ('invitation:employee', 'access', 'Invite employees for self-onboarding'),
    ('audit:read', 'audit', 'View and export company audit log'),
    ('org:read', 'organization', 'View departments, designations, locations, holidays and schedules'),
    ('org:manage', 'organization', 'Manage departments, designations, locations, holidays and schedules'),
    ('employee:read', 'employee', 'View full employee records'),
    ('employee:read_basic', 'employee', 'View employee name, code and department only'),
    ('employee:manage', 'employee', 'Create and update employees and employment status'),
    ('employee:import', 'employee', 'Bulk import employees'),
    ('employee:bank:read', 'employee', 'View masked employee bank details'),
    ('employee:bank:manage', 'employee', 'Verify or reject employee bank details'),
    ('document:read', 'document', 'View and download employee documents'),
    ('document:manage', 'document', 'Upload and archive employee documents'),
    ('announcement:manage', 'notification', 'Create and publish announcements'),
    ('attendance:read', 'attendance', 'View company attendance'),
    ('attendance:manage', 'attendance', 'Create, edit and import attendance'),
    ('attendance_correction:decide', 'attendance', 'Approve or reject attendance corrections'),
    ('leave_policy:read', 'leave', 'View leave types and policies'),
    ('leave_policy:manage', 'leave', 'Manage leave types and policy versions'),
    ('leave:read', 'leave', 'View company leave requests and balances'),
    ('leave:decide', 'leave', 'Approve or reject leave requests'),
    ('leave:admin', 'leave', 'Administrative leave actions and balance adjustments'),
    ('team:read', 'employee', 'View own reporting team'),
    ('salary:read', 'compensation', 'View salary components, structures and assignments'),
    ('salary:manage', 'compensation', 'Manage salary components, structures and assignments'),
    ('payroll_period:read', 'payroll', 'View payroll periods and readiness'),
    ('payroll_period:manage', 'payroll', 'Create, lock and configure payroll periods'),
    ('payroll_input:manage', 'payroll', 'Manage variable payroll inputs'),
    ('payroll_run:read', 'payroll', 'View payroll runs and employee results'),
    ('payroll_run:create', 'payroll', 'Create payroll runs'),
    ('payroll_run:calculate', 'payroll', 'Calculate and recalculate payroll runs'),
    ('payroll_run:submit', 'payroll', 'Submit and withdraw payroll runs'),
    ('payroll_run:approve', 'approval', 'Approve or reject submitted payroll runs'),
    ('payroll_run:finalize', 'payroll', 'Finalize approved payroll runs'),
    ('payslip:read', 'payslip', 'View company payslips'),
    ('payslip:generate', 'payslip', 'Generate payslips'),
    ('payslip:publish', 'payslip', 'Publish payslips to employees'),
    ('payment:read', 'payment', 'View payment batches and transactions'),
    ('payment:manage', 'payment', 'Create, authorize and reconcile payment batches'),
    ('report:admin', 'reporting', 'Company admin reports'),
    ('report:hr', 'reporting', 'HR reports'),
    ('report:payroll', 'reporting', 'Payroll reports'),
    ('report:finance', 'reporting', 'Finance reports'),
    ('report:team', 'reporting', 'Team reports'),
    ('self:profile', 'self', 'View and update own profile'),
    ('self:attendance', 'self', 'View own attendance, check in/out and request corrections'),
    ('self:leave', 'self', 'View balances and manage own leave requests'),
    ('self:payslip', 'self', 'View and download own published payslips'),
    ('self:notification', 'self', 'Read own notifications and announcements');

insert into payflow.role_permissions (role_id, permission_id)
select r.id, p.id
from payflow.roles r
join (values
    ('COMPANY_ADMIN', array[
        'company:read', 'company:update', 'payroll_settings:read', 'payroll_settings:manage',
        'membership:read', 'membership:manage', 'invitation:employee', 'audit:read',
        'org:read', 'org:manage', 'employee:read', 'attendance:read', 'leave_policy:read', 'leave:read',
        'salary:read', 'payroll_period:read', 'payroll_run:read', 'payment:read', 'announcement:manage',
        'report:admin', 'report:hr', 'self:notification'
    ]),
    ('HR', array[
        'company:read', 'membership:read', 'invitation:employee', 'org:read', 'org:manage',
        'employee:read', 'employee:manage', 'employee:import', 'employee:bank:read',
        'document:read', 'document:manage', 'announcement:manage',
        'attendance:read', 'attendance:manage', 'attendance_correction:decide',
        'leave_policy:read', 'leave_policy:manage', 'leave:read', 'leave:decide', 'leave:admin',
        'salary:read', 'report:hr', 'self:notification'
    ]),
    ('PAYROLL_ADMIN', array[
        'company:read', 'payroll_settings:read', 'org:read', 'employee:read',
        'employee:bank:read', 'employee:bank:manage', 'attendance:read', 'leave:read', 'leave_policy:read',
        'salary:read', 'salary:manage', 'payroll_period:read', 'payroll_period:manage', 'payroll_input:manage',
        'payroll_run:read', 'payroll_run:create', 'payroll_run:calculate', 'payroll_run:submit',
        'payroll_run:finalize', 'payslip:read', 'payslip:generate', 'payslip:publish', 'payment:read',
        'report:payroll', 'self:notification'
    ]),
    ('FINANCE', array[
        'company:read', 'payroll_settings:read', 'employee:read_basic', 'employee:bank:read', 'salary:read',
        'payroll_period:read', 'payroll_run:read', 'payroll_run:approve', 'payroll_run:finalize',
        'payslip:read', 'payment:read', 'payment:manage', 'report:finance', 'self:notification'
    ]),
    ('MANAGER', array[
        'org:read', 'team:read', 'attendance_correction:decide', 'leave:decide', 'report:team', 'self:notification'
    ]),
    ('EMPLOYEE', array[
        'self:profile', 'self:attendance', 'self:leave', 'self:payslip', 'self:notification'
    ])
) as grants (role_code, permission_codes) on grants.role_code = r.code
join payflow.permissions p on p.code = any (grants.permission_codes);
