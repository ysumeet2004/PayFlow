package com.payflow.payroll.settings;

import jakarta.validation.constraints.NotNull;

public record ActivateRequest(@NotNull Long version) {
}
