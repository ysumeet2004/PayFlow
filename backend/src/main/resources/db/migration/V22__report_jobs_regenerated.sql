alter table payflow.report_jobs drop constraint report_jobs_completed_consistent;
alter table payflow.report_jobs add constraint report_jobs_completed_consistent check ((status = 'COMPLETED') = (row_count is not null));
