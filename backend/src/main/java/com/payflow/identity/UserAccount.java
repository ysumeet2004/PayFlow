package com.payflow.identity;

import java.time.OffsetDateTime;
import java.util.UUID;

public record UserAccount(
        UUID id,
        String email,
        String fullName,
        String passwordHash,
        String status,
        boolean platformAdmin,
        int failedLoginCount,
        OffsetDateTime lockedUntil) {

    public boolean isLocked() {
        return lockedUntil != null && lockedUntil.isAfter(OffsetDateTime.now());
    }
}
