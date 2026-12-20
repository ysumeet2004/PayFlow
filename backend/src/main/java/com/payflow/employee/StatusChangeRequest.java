package com.payflow.employee;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;

public record StatusChangeRequest(
        @NotNull @Pattern(regexp = "ACTIVE|ON_LEAVE|NOTICE_PERIOD|TERMINATED") String toStatus,
        @NotNull LocalDate effectiveDate,
        @Size(max = 500) String reason,
        @NotNull Long version) {
}
