package com.payflow.identity.dto;

import jakarta.validation.constraints.NotNull;
import java.util.UUID;

public record SwitchCompanyRequest(@NotNull UUID companyId) {
}
