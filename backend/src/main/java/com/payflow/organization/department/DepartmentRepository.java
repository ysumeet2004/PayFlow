package com.payflow.organization.department;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface DepartmentRepository extends JpaRepository<Department, UUID> {

    Optional<Department> findByIdAndCompanyId(UUID id, UUID companyId);

    @Query(value = """
            with recursive ancestors as (
                select d.id, d.parent_id from payflow.departments d where d.id = :startId and d.company_id = :companyId
                union all
                select p.id, p.parent_id from payflow.departments p join ancestors a on p.id = a.parent_id
                where p.company_id = :companyId
            )
            select exists (select 1 from ancestors where id = :candidateId)
            """, nativeQuery = true)
    boolean isAncestorOrSelf(UUID companyId, UUID startId, UUID candidateId);

    @Query(value = """
            select count(*) from payflow.employees e
            where e.company_id = :companyId and e.department_id = :departmentId and e.employment_status <> 'TERMINATED'
            """, nativeQuery = true)
    long countActiveEmployees(UUID companyId, UUID departmentId);

    @Query(value = """
            select count(*) from payflow.departments d
            where d.company_id = :companyId and d.parent_id = :departmentId and d.status = 'ACTIVE'
            """, nativeQuery = true)
    long countActiveChildren(UUID companyId, UUID departmentId);

    @Query(value = """
            select exists (select 1 from payflow.employees e
            where e.company_id = :companyId and e.id = :employeeId and e.employment_status in ('ACTIVE', 'ON_LEAVE', 'NOTICE_PERIOD'))
            """, nativeQuery = true)
    boolean employeeIsActive(UUID companyId, UUID employeeId);
}
