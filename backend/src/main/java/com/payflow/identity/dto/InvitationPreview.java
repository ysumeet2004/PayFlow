package com.payflow.identity.dto;

import java.time.OffsetDateTime;
import java.util.List;

public record InvitationPreview(String companyName, String email, String fullName, List<String> roleCodes, String purpose,
        String status, OffsetDateTime expiresAt, boolean accountExists) {
}
