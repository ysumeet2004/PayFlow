package com.payflow.notification;

import com.payflow.notification.AnnouncementService.AnnouncementRequest;
import com.payflow.notification.AnnouncementService.AnnouncementView;
import com.payflow.notification.NotificationService.Inbox;
import com.payflow.shared.api.ApiResponse;
import com.payflow.shared.security.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class NotificationController {

    public record VersionRequest(@NotNull Long version) {
    }

    private final NotificationService notifications;
    private final AnnouncementService announcements;

    public NotificationController(NotificationService notifications, AnnouncementService announcements) {
        this.notifications = notifications;
        this.announcements = announcements;
    }

    @GetMapping("/me/notifications")
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<Inbox> inbox(@RequestParam(defaultValue = "false") boolean unreadOnly) {
        return ApiResponse.ok(notifications.inbox(CurrentUser.companyId(), CurrentUser.userId(), unreadOnly));
    }

    @PostMapping("/me/notifications/{id}/read")
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<Void> read(@PathVariable UUID id) {
        notifications.markRead(CurrentUser.companyId(), CurrentUser.userId(), id);
        return ApiResponse.ok("Marked as read", null);
    }

    @PostMapping("/me/notifications/read-all")
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<Map<String, Integer>> readAll() {
        return ApiResponse.ok(Map.of("updated", notifications.markAllRead(CurrentUser.companyId(), CurrentUser.userId())));
    }

    @GetMapping("/me/announcements")
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<List<AnnouncementView>> feed() {
        return ApiResponse.ok(announcements.feed(CurrentUser.companyId(), CurrentUser.userId(), CurrentUser.get().employeeId()));
    }

    @PostMapping("/me/announcements/{id}/read")
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<Void> readAnnouncement(@PathVariable UUID id) {
        announcements.markRead(CurrentUser.companyId(), CurrentUser.userId(), CurrentUser.get().employeeId(), id);
        return ApiResponse.ok("Marked as read", null);
    }

    @GetMapping("/announcements")
    @PreAuthorize("hasAuthority('announcement:manage')")
    public ApiResponse<List<AnnouncementView>> list() {
        return ApiResponse.ok(announcements.list(CurrentUser.companyId()));
    }

    @PostMapping("/announcements")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('announcement:manage')")
    public ApiResponse<AnnouncementView> create(@Valid @RequestBody AnnouncementRequest request) {
        return ApiResponse.ok("Draft saved", announcements.create(CurrentUser.companyId(), CurrentUser.userId(), request));
    }

    @PutMapping("/announcements/{id}")
    @PreAuthorize("hasAuthority('announcement:manage')")
    public ApiResponse<AnnouncementView> update(@PathVariable UUID id, @Valid @RequestBody AnnouncementRequest request) {
        return ApiResponse.ok("Draft saved", announcements.update(CurrentUser.companyId(), id, request));
    }

    @PostMapping("/announcements/{id}/{action:publish|archive}")
    @PreAuthorize("hasAuthority('announcement:manage')")
    public ApiResponse<AnnouncementView> transition(@PathVariable UUID id, @PathVariable String action, @Valid @RequestBody VersionRequest request) {
        return ApiResponse.ok(announcements.transition(CurrentUser.companyId(), id, action, request.version()));
    }

    @DeleteMapping("/announcements/{id}")
    @PreAuthorize("hasAuthority('announcement:manage')")
    public ApiResponse<Void> delete(@PathVariable UUID id, @RequestParam long version) {
        announcements.delete(CurrentUser.companyId(), id, version);
        return ApiResponse.ok("Draft deleted", null);
    }
}
