package com.payflow.identity.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record AcceptInvitationRequest(
        @NotBlank @Size(min = 20, max = 100) String token,
        @Size(min = 2, max = 120) String fullName,
        @Size(max = 128) String password) {
}
