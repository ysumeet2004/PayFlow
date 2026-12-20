package com.payflow.notification;

import com.payflow.shared.event.Notify;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
class NotificationListener {

    private static final Logger log = LoggerFactory.getLogger(NotificationListener.class);

    private final NotificationService notifications;

    NotificationListener(NotificationService notifications) {
        this.notifications = notifications;
    }

    @TransactionalEventListener
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void on(Notify n) {
        try {
            if (n.employeeId() != null) {
                notifications.toEmployee(n.companyId(), n.employeeId(), n.type(), n.title(), n.message(), n.referenceType(), n.referenceId());
            }
            if (n.permission() != null) {
                notifications.toPermission(n.companyId(), n.permission(), n.exceptUserId(), n.type(), n.title(), n.message(), n.referenceType(),
                        n.referenceId());
            }
            if (!n.userIds().isEmpty()) {
                notifications.toUsers(n.companyId(), n.userIds(), n.type(), n.title(), n.message(), n.referenceType(), n.referenceId());
            }
        } catch (RuntimeException e) {
            log.warn("Notification {} for {} {} was not delivered", n.type(), n.referenceType(), n.referenceId(), e);
        }
    }
}
