package com.syncspace.notifications;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.syncspace.auth.User;
import com.syncspace.common.NotFoundException;
import com.syncspace.realtime.RealtimeEvent;
import com.syncspace.realtime.RealtimeEventPublisher;
import com.syncspace.workspace.Workspace;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Notifications. The PostgreSQL row is the source of truth; the
 * NOTIFICATION_CREATED event on the recipient's
 * {@code /user/queue/notifications} is a live hint sent only after the
 * transaction commits, so a client that missed it recovers from
 * GET /notifications. A notification for a user who does not exist is a
 * programming error (callers resolve the recipient first); marking
 * someone else's notification read is a 404 (existence is not leaked).
 */
@Service
public class NotificationService {

    /** Maximum notifications returned per list call. */
    public static final int MAX_PAGE_SIZE = 50;

    private final NotificationRepository notifications;
    private final RealtimeEventPublisher publisher;
    private final ObjectMapper objectMapper;

    public NotificationService(
            NotificationRepository notifications,
            RealtimeEventPublisher publisher,
            ObjectMapper objectMapper) {
        this.notifications = notifications;
        this.publisher = publisher;
        this.objectMapper = objectMapper;
    }

    /**
     * Persists a notification and delivers it live to the recipient.
     * No-op when the recipient is null (callers pass null when there is
     * nobody to notify, e.g. an unassigned task).
     */
    @Transactional
    public NotificationDto notify(User recipient, Workspace workspace, Notification.Type type,
                                  String title, String body, UUID resourceId, UUID actorId) {
        if (recipient == null) {
            return null;
        }
        Notification notification = notifications.save(
                new Notification(recipient, workspace, type, title, body, resourceId));
        NotificationDto dto = toDto(notification);
        publishAfterCommit(RealtimeEvent.create("NOTIFICATION_CREATED",
                workspace == null ? null : workspace.getId(),
                notification.getId(), actorId, 1, Map.of("notification", toPayloadMap(dto))),
                recipient.getId());
        return dto;
    }

    @Transactional(readOnly = true)
    public List<NotificationDto> listNotifications(UUID userId, boolean unreadOnly) {
        List<Notification> rows = unreadOnly
                ? notifications.findByUserIdAndReadAtIsNullOrderByCreatedAtDesc(
                        userId, PageRequest.of(0, MAX_PAGE_SIZE))
                : notifications.findByUserIdOrderByCreatedAtDesc(
                        userId, PageRequest.of(0, MAX_PAGE_SIZE));
        return rows.stream().map(this::toDto).toList();
    }

    @Transactional(readOnly = true)
    public long unreadCount(UUID userId) {
        return notifications.countByUserIdAndReadAtIsNull(userId);
    }

    @Transactional
    public NotificationDto markRead(UUID userId, UUID notificationId) {
        Notification notification = notifications.findById(notificationId)
                .orElseThrow(() -> new NotFoundException("Notification not found"));
        if (!notification.getUser().getId().equals(userId)) {
            throw new NotFoundException("Notification not found");
        }
        if (notification.getReadAt() == null) {
            notification.setReadAt(Instant.now());
            notification = notifications.save(notification);
        }
        return toDto(notification);
    }

    @Transactional
    public long markAllRead(UUID userId) {
        return notifications.markAllRead(userId, Instant.now());
    }

    private void publishAfterCommit(RealtimeEvent event, UUID recipientId) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    publisher.publishToUser(recipientId, event, "/queue/notifications");
                }
            });
        } else {
            publisher.publishToUser(recipientId, event, "/queue/notifications");
        }
    }

    private Map<String, Object> toPayloadMap(NotificationDto dto) {
        @SuppressWarnings("unchecked")
        Map<String, Object> map = objectMapper.convertValue(dto, Map.class);
        return map;
    }

    private NotificationDto toDto(Notification notification) {
        return new NotificationDto(
                notification.getId(),
                notification.getUser().getId(),
                notification.getWorkspace() == null ? null : notification.getWorkspace().getId(),
                notification.getType(), notification.getTitle(), notification.getBody(),
                notification.getResourceId(), notification.getReadAt(), notification.getCreatedAt());
    }

    public record NotificationDto(UUID id, UUID userId, UUID workspaceId,
                                  Notification.Type type, String title, String body,
                                  UUID resourceId, Instant readAt, Instant createdAt) {
    }
}
