package com.payflow.shared.event;

import java.util.List;
import java.util.UUID;

public record Notify(UUID companyId, UUID employeeId, String permission, List<UUID> userIds, UUID exceptUserId, String type, String title,
        String message, String referenceType, UUID referenceId) {

    public static Notify employee(UUID companyId, UUID employeeId, String type, String title, String message, String refType, UUID refId) {
        return new Notify(companyId, employeeId, null, List.of(), null, type, title, message, refType, refId);
    }

    public static Notify permission(UUID companyId, String permission, UUID except, String type, String title, String message, String refType,
            UUID refId) {
        return new Notify(companyId, null, permission, List.of(), except, type, title, message, refType, refId);
    }

    public static Notify users(UUID companyId, List<UUID> userIds, String type, String title, String message, String refType, UUID refId) {
        return new Notify(companyId, null, null, userIds, null, type, title, message, refType, refId);
    }
}
