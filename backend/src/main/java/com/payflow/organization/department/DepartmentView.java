package com.payflow.organization.department;

import java.time.OffsetDateTime;
import java.util.UUID;

public record DepartmentView(
        UUID id,
        String code,
        String name,
        String description,
        UUID parentId,
        String parentName,
        UUID headEmployeeId,
        String headEmployeeName,
        String status,
        long employeeCount,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt,
        long version) {
}
