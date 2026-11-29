package com.syncspace.notifications;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.syncspace.auth.User;
import com.syncspace.common.NotFoundException;
import com.syncspace.realtime.RealtimeEvent;
import com.syncspace.realtime.RealtimeEventPublisher;
import com.syncspace.workspace.Workspace;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NotificationServiceTest {

    @Mock
    private NotificationRepository notifications;

    @Mock
    private RealtimeEventPublisher publisher;

    private NotificationService service;
    private User recipient;
    private User stranger;
    private Workspace workspace;
    private Notification notification;

    @BeforeEach
    void setUp() {
        service = new NotificationService(notifications, publisher,
                new ObjectMapper().findAndRegisterModules());
        recipient = user("ana@example.com", "Ana");
        stranger = user("mallory@example.com", "Mallory");
        workspace = new Workspace("Team", "desc", recipient);
        ReflectionTestUtils.setField(workspace, "id", UUID.randomUUID());
        notification = new Notification(recipient, workspace, Notification.Type.TASK_ASSIGNED,
                "Task assigned to you", "Ana assigned you \"Ship it\"", UUID.randomUUID());
        ReflectionTestUtils.setField(notification, "id", UUID.randomUUID());
        ReflectionTestUtils.setField(notification, "createdAt", Instant.now());
    }

    private User user(String email, String displayName) {
        User user = new User(email, displayName, "hashed");
        ReflectionTestUtils.setField(user, "id", UUID.randomUUID());
        return user;
    }

    @Test
    void notifyPersistsAndDeliversToTheRecipientsQueue() {
        when(notifications.save(any(Notification.class))).thenAnswer(inv -> {
            Notification saved = inv.getArgument(0);
            ReflectionTestUtils.setField(saved, "id", UUID.randomUUID());
            ReflectionTestUtils.setField(saved, "createdAt", Instant.now());
            return saved;
        });

        NotificationService.NotificationDto dto = service.notify(recipient, workspace,
                Notification.Type.TASK_ASSIGNED, "Task assigned to you", "body",
                UUID.randomUUID(), UUID.randomUUID());

        assertThat(dto.userId()).isEqualTo(recipient.getId());
        assertThat(dto.type()).isEqualTo(Notification.Type.TASK_ASSIGNED);
        verify(notifications).save(any(Notification.class));
        ArgumentCaptor<RealtimeEvent> event = ArgumentCaptor.forClass(RealtimeEvent.class);
        verify(publisher).publishToUser(eq(recipient.getId()), event.capture(),
                eq("/queue/notifications"));
        assertThat(event.getValue().eventType()).isEqualTo("NOTIFICATION_CREATED");
    }

    @Test
    void notifyWithNullRecipientIsANoOp() {
        assertThat(service.notify(null, workspace, Notification.Type.MENTION,
                "t", "b", null, null)).isNull();
        verify(notifications, org.mockito.Mockito.never()).save(any());
    }

    @Test
    void listUnreadOnlyFiltersReadOnes() {
        when(notifications.findByUserIdAndReadAtIsNullOrderByCreatedAtDesc(
                eq(recipient.getId()), any(Pageable.class)))
                .thenReturn(List.of(notification));
        assertThat(service.listNotifications(recipient.getId(), true)).hasSize(1);
        verify(notifications).findByUserIdAndReadAtIsNullOrderByCreatedAtDesc(
                eq(recipient.getId()), any(Pageable.class));
    }

    @Test
    void markReadRejectsAnotherUsersNotification() {
        when(notifications.findById(notification.getId())).thenReturn(Optional.of(notification));
        assertThatThrownBy(() -> service.markRead(stranger.getId(), notification.getId()))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    void markAllReadReturnsTheMarkedCount() {
        when(notifications.markAllRead(eq(recipient.getId()), any(Instant.class))).thenReturn(3);
        assertThat(service.markAllRead(recipient.getId())).isEqualTo(3);
    }
}
