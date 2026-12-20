package com.payflow.organization.department;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.UUID;

public record DepartmentRequest(
        @NotBlank @Size(min = 2, max = 80) String name,
        @Pattern(regexp = "^$|[A-Za-z0-9_-]{2,20}") String code,
        @Size(max = 500) String description,
        UUID parentId,
        UUID headEmployeeId,
        Long version) {
}
