package com.payflow.organization.department;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.hibernate.annotations.Generated;
import org.hibernate.generator.EventType;

@Entity
@Table(name = "departments", schema = "payflow")
public class Department {

    public enum Status { ACTIVE, ARCHIVED }

    @Id
    private UUID id;

    @Column(name = "company_id", nullable = false, updatable = false)
    private UUID companyId;

    private String code;

    @Column(nullable = false)
    private String name;

    private String description;

    @Column(name = "parent_id")
    private UUID parentId;

    @Column(name = "head_employee_id")
    private UUID headEmployeeId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Status status;

    @Column(name = "archived_at")
    private OffsetDateTime archivedAt;

    @Generated(event = EventType.INSERT)
    @Column(name = "created_at", insertable = false, updatable = false)
    private OffsetDateTime createdAt;

    @Generated(event = {EventType.INSERT, EventType.UPDATE})
    @Column(name = "updated_at", insertable = false, updatable = false)
    private OffsetDateTime updatedAt;

    @Version
    private Long version;

    protected Department() {
    }

    public static Department create(UUID companyId, String name, String code, String description) {
        Department department = new Department();
        department.id = UUID.randomUUID();
        department.companyId = companyId;
        department.status = Status.ACTIVE;
        department.rename(name, code, description);
        return department;
    }

    public void rename(String name, String code, String description) {
        this.name = name.trim();
        this.code = code == null || code.isBlank() ? null : code.trim().toUpperCase(java.util.Locale.ROOT);
        this.description = description == null || description.isBlank() ? null : description.trim();
    }

    public void assignParent(UUID parentId) {
        this.parentId = parentId;
    }

    public void assignHead(UUID headEmployeeId) {
        this.headEmployeeId = headEmployeeId;
    }

    public void archive() {
        this.status = Status.ARCHIVED;
        this.archivedAt = OffsetDateTime.now();
    }

    public void restore() {
        this.status = Status.ACTIVE;
        this.archivedAt = null;
    }

    public UUID getId() {
        return id;
    }

    public UUID getCompanyId() {
        return companyId;
    }

    public String getCode() {
        return code;
    }

    public String getName() {
        return name;
    }

    public String getDescription() {
        return description;
    }

    public UUID getParentId() {
        return parentId;
    }

    public UUID getHeadEmployeeId() {
        return headEmployeeId;
    }

    public Status getStatus() {
        return status;
    }

    public OffsetDateTime getArchivedAt() {
        return archivedAt;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }

    public OffsetDateTime getUpdatedAt() {
        return updatedAt;
    }

    public long getVersion() {
        return version == null ? 0 : version;
    }
}
