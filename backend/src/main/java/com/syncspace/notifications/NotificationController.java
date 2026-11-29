package com.syncspace.notifications;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The signed-in user's notifications. Everything here is scoped to the
 * caller; another user's notifications are never visible (marking one
 * read is a 404).
 */
@RestController
@RequestMapping("/api/v1/notifications")
public class NotificationController {

    private final NotificationService notificationService;

    public NotificationController(NotificationService notificationService) {
        this.notificationService = notificationService;
    }

    @GetMapping
    public List<NotificationService.NotificationDto> listNotifications(
            @AuthenticationPrincipal UUID userId,
            @RequestParam(defaultValue = "false") boolean unreadOnly) {
        return notificationService.listNotifications(userId, unreadOnly);
    }

    @GetMapping("/unread-count")
    public Map<String, Long> unreadCount(@AuthenticationPrincipal UUID userId) {
        return Map.of("unreadCount", notificationService.unreadCount(userId));
    }

    @PostMapping("/{notificationId}/read")
    public NotificationService.NotificationDto markRead(
            @AuthenticationPrincipal UUID userId,
            @PathVariable UUID notificationId) {
        return notificationService.markRead(userId, notificationId);
    }

    @PostMapping("/read-all")
    public Map<String, Long> markAllRead(@AuthenticationPrincipal UUID userId) {
        return Map.of("markedRead", notificationService.markAllRead(userId));
    }
}
