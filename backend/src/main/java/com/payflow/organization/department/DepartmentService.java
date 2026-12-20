package com.payflow.organization.department;

import com.payflow.audit.AuditService;
import com.payflow.shared.api.PageQuery;
import com.payflow.shared.api.PageResult;
import com.payflow.shared.error.ApiException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DepartmentService {

    private static final String ENTITY = "DEPARTMENT";

    private final DepartmentRepository repository;
    private final DepartmentQueries queries;
    private final AuditService audit;

    public DepartmentService(DepartmentRepository repository, DepartmentQueries queries, AuditService audit) {
        this.repository = repository;
        this.queries = queries;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public PageResult<DepartmentView> list(UUID companyId, String status, String search, PageQuery page) {
        if (status != null && !status.equals("ACTIVE") && !status.equals("ARCHIVED")) {
            throw ApiException.validation("status", "must be ACTIVE or ARCHIVED");
        }
        return queries.list(companyId, status, search, page);
    }

    @Transactional(readOnly = true)
    public DepartmentView get(UUID companyId, UUID id) {
        return queries.find(companyId, id).orElseThrow(() -> ApiException.notFound("Department"));
    }

    @Transactional
    public DepartmentView create(UUID companyId, DepartmentRequest request) {
        Department department = Department.create(companyId, request.name(), request.code(), request.description());
        applyRelations(companyId, department, request);
        repository.saveAndFlush(department);
        audit.record("DEPARTMENT_CREATED", ENTITY, department.getId(), AuditService.change(null, snapshot(department)), null);
        return get(companyId, department.getId());
    }

    @Transactional
    public DepartmentView update(UUID companyId, UUID id, DepartmentRequest request) {
        Department department = load(companyId, id);
        checkVersion(department, request.version());
        Map<String, Object> before = snapshot(department);
        department.rename(request.name(), request.code(), request.description());
        applyRelations(companyId, department, request);
        repository.saveAndFlush(department);
        audit.record("DEPARTMENT_UPDATED", ENTITY, id, AuditService.change(before, snapshot(department)), null);
        return get(companyId, id);
    }

    @Transactional
    public DepartmentView archive(UUID companyId, UUID id) {
        Department department = load(companyId, id);
        if (department.getStatus() == Department.Status.ARCHIVED) {
            return get(companyId, id);
        }
        if (repository.countActiveEmployees(companyId, id) > 0) {
            throw ApiException.conflict("DEPARTMENT_IN_USE", "Move active employees out of this department before archiving it");
        }
        if (repository.countActiveChildren(companyId, id) > 0) {
            throw ApiException.conflict("DEPARTMENT_HAS_CHILDREN", "Archive or move sub-departments first");
        }
        department.archive();
        repository.saveAndFlush(department);
        audit.record("DEPARTMENT_ARCHIVED", ENTITY, id);
        return get(companyId, id);
    }

    @Transactional
    public DepartmentView restore(UUID companyId, UUID id) {
        Department department = load(companyId, id);
        if (department.getStatus() == Department.Status.ACTIVE) {
            return get(companyId, id);
        }
        if (department.getParentId() != null
                && load(companyId, department.getParentId()).getStatus() == Department.Status.ARCHIVED) {
            throw ApiException.rule("PARENT_ARCHIVED", "Restore the parent department first");
        }
        department.restore();
        repository.saveAndFlush(department);
        audit.record("DEPARTMENT_RESTORED", ENTITY, id);
        return get(companyId, id);
    }

    private void applyRelations(UUID companyId, Department department, DepartmentRequest request) {
        if (request.parentId() != null) {
            Department parent = repository.findByIdAndCompanyId(request.parentId(), companyId)
                    .orElseThrow(() -> ApiException.validation("parentId", "does not exist"));
            if (parent.getStatus() == Department.Status.ARCHIVED) {
                throw ApiException.validation("parentId", "is archived");
            }
            if (repository.isAncestorOrSelf(companyId, parent.getId(), department.getId())) {
                throw ApiException.rule("DEPARTMENT_CYCLE", "A department cannot be placed under itself or its own sub-department");
            }
        }
        department.assignParent(request.parentId());
        if (request.headEmployeeId() != null && !repository.employeeIsActive(companyId, request.headEmployeeId())) {
            throw ApiException.validation("headEmployeeId", "does not exist or is not active");
        }
        department.assignHead(request.headEmployeeId());
    }

    private Department load(UUID companyId, UUID id) {
        return repository.findByIdAndCompanyId(id, companyId).orElseThrow(() -> ApiException.notFound("Department"));
    }

    private static void checkVersion(Department department, Long expected) {
        if (com.payflow.shared.api.Versions.require(expected) != department.getVersion()) {
            throw ApiException.conflict("STALE_UPDATE", "The department was changed by someone else; reload and try again");
        }
    }

    private static Map<String, Object> snapshot(Department d) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("name", d.getName());
        map.put("code", d.getCode());
        map.put("description", d.getDescription());
        map.put("parentId", d.getParentId() == null ? null : d.getParentId().toString());
        map.put("headEmployeeId", d.getHeadEmployeeId() == null ? null : d.getHeadEmployeeId().toString());
        map.put("status", d.getStatus().name());
        return map;
    }
}
