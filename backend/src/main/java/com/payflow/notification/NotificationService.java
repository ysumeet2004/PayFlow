package com.payflow.notification;

import com.payflow.shared.error.ApiException;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NotificationService {

    public record NotificationView(UUID id, String type, String title, String message, String referenceType, UUID referenceId,
            OffsetDateTime readAt, OffsetDateTime createdAt) {
    }

    public record Inbox(long unreadCount, List<NotificationView> items) {
    }

    private final JdbcClient jdbc;

    public NotificationService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void toEmployee(UUID companyId, UUID employeeId, String type, String title, String message, String refType, UUID refId) {
        if (employeeId == null) {
            return;
        }
        List<UUID> users = jdbc.sql("""
                select user_id from payflow.memberships where company_id = :c and employee_id = :e and status = 'ACTIVE'
                """).param("c", companyId).param("e", employeeId).query(UUID.class).list();
        toUsers(companyId, users, type, title, message, refType, refId);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void toPermission(UUID companyId, String permission, UUID except, String type, String title, String message, String refType,
            UUID refId) {
        List<UUID> users = jdbc.sql("""
                select distinct m.user_id from payflow.memberships m
                join payflow.membership_roles mr on mr.company_id = m.company_id and mr.membership_id = m.id
                join payflow.role_permissions rp on rp.role_id = mr.role_id
                join payflow.permissions p on p.id = rp.permission_id
                where m.company_id = :c and m.status = 'ACTIVE' and p.code = :perm
                """).param("c", companyId).param("perm", permission).query(UUID.class).list();
        toUsers(companyId, users.stream().filter(u -> !u.equals(except)).toList(), type, title, message, refType, refId);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void toUsers(UUID companyId, Collection<UUID> userIds, String type, String title, String message, String refType, UUID refId) {
        Set<UUID> unique = new LinkedHashSet<>(userIds);
        unique.remove(null);
        for (UUID user : unique) {
            jdbc.sql("""
                    insert into payflow.notifications (company_id, user_id, type, title, message, reference_type, reference_id)
                    values (:c, :u, :t, :title, :m, :rt, :rid)
                    """).param("c", companyId).param("u", user).param("t", type).param("title", cut(title, 160)).param("m", cut(message, 1000))
                    .param("rt", refType).param("rid", refId).update();
        }
    }

    @Transactional(readOnly = true)
    public Inbox inbox(UUID companyId, UUID userId, boolean unreadOnly) {
        List<NotificationView> items = jdbc.sql("""
                select id, type, title, message, reference_type, reference_id, read_at, created_at from payflow.notifications
                where company_id = :c and user_id = :u and (not :unread or read_at is null) order by created_at desc limit 100
                """).param("c", companyId).param("u", userId).param("unread", unreadOnly)
                .query((rs, n) -> new NotificationView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getObject(6, UUID.class), rs.getObject(7, OffsetDateTime.class), rs.getObject(8, OffsetDateTime.class)))
                .list();
        long unread = jdbc.sql("select count(*) from payflow.notifications where company_id = :c and user_id = :u and read_at is null")
                .param("c", companyId).param("u", userId).query(Long.class).single();
        return new Inbox(unread, items);
    }

    @Transactional
    public void markRead(UUID companyId, UUID userId, UUID id) {
        int rows = jdbc.sql("""
                update payflow.notifications set read_at = coalesce(read_at, now()) where company_id = :c and user_id = :u and id = :id
                """).param("c", companyId).param("u", userId).param("id", id).update();
        if (rows == 0) {
            throw ApiException.notFound("Notification");
        }
    }

    @Transactional
    public int markAllRead(UUID companyId, UUID userId) {
        return jdbc.sql("update payflow.notifications set read_at = now() where company_id = :c and user_id = :u and read_at is null")
                .param("c", companyId).param("u", userId).update();
    }

    private static String cut(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }
}
