create index membership_roles_role_idx on payflow.membership_roles (role_id);
create index refresh_tokens_company_idx on payflow.refresh_tokens (company_id);
create index announcement_reads_company_user_idx on payflow.announcement_reads (company_id, user_id);
