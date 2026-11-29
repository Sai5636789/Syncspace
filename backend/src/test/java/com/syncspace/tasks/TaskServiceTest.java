package com.syncspace.tasks;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.syncspace.auth.User;
import com.syncspace.auth.UserRepository;
import com.syncspace.common.ForbiddenException;
import com.syncspace.common.NotFoundException;
import com.syncspace.notifications.NotificationService;
import com.syncspace.realtime.RealtimeEvent;
import com.syncspace.realtime.RealtimeEventPublisher;
import com.syncspace.workspace.Workspace;
import com.syncspace.workspace.WorkspaceMember;
import com.syncspace.workspace.WorkspaceMemberRepository;
import com.syncspace.workspace.WorkspaceRole;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TaskServiceTest {

    @Mock
    private TaskRepository tasks;

    @Mock
    private TaskActivityRepository activity;

    @Mock
    private WorkspaceMemberRepository members;

    @Mock
    private UserRepository users;

    @Mock
    private NotificationService notificationService;

    @Mock
    private RealtimeEventPublisher publisher;

    private TaskService service;
    private User owner;
    private User member;
    private User viewer;
    private User stranger;
    private Workspace workspace;
    private Task task;

    @BeforeEach
    void setUp() {
        service = new TaskService(tasks, activity, members, users, notificationService, publisher,
                new ObjectMapper().findAndRegisterModules());
        owner = user("owner@example.com", "Owner");
        member = user("member@example.com", "Member");
        viewer = user("viewer@example.com", "Viewer");
        stranger = user("stranger@example.com", "Stranger");
        workspace = new Workspace("Team", "desc", owner);
        ReflectionTestUtils.setField(workspace, "id", UUID.randomUUID());
        task = new Task(workspace, "Ship it", owner, Task.POSITION_STEP);
        ReflectionTestUtils.setField(task, "id", UUID.randomUUID());
        ReflectionTestUtils.setField(task, "version", 3L);
        ReflectionTestUtils.setField(task, "createdAt", Instant.now());
        ReflectionTestUtils.setField(task, "updatedAt", Instant.now());
    }

    private User user(String email, String displayName) {
        User user = new User(email, displayName, "hashed");
        ReflectionTestUtils.setField(user, "id", UUID.randomUUID());
        return user;
    }

    private void mockMembership(User user, WorkspaceRole role) {
        when(members.findByWorkspaceIdAndUserId(workspace.getId(), user.getId()))
                .thenReturn(Optional.of(new WorkspaceMember(workspace, user, role)));
    }

    @Test
    void listTasksRequiresMembership() {
        assertThatThrownBy(() -> service.listTasks(stranger.getId(), workspace.getId()))
                .isInstanceOf(NotFoundException.class);
        verify(tasks, never()).findByWorkspaceIdOrderByStatusAscPositionAsc(any());
    }

    @Test
    void createTaskAppendsAtEndOfTodoColumnAndBroadcasts() {
        mockMembership(member, WorkspaceRole.MEMBER);
        when(tasks.maxPositionInStatus(workspace.getId(), TaskStatus.TODO)).thenReturn(2048.0);
        when(tasks.save(any(Task.class))).thenAnswer(inv -> {
            Task saved = inv.getArgument(0);
            ReflectionTestUtils.setField(saved, "id", UUID.randomUUID());
            return saved;
        });

        TaskService.TaskDto dto = service.createTask(member.getId(), workspace.getId(),
                "  New task  ", "desc", null, null, null);

        assertThat(dto.title()).isEqualTo("New task");
        assertThat(dto.status()).isEqualTo(TaskStatus.TODO);
        assertThat(dto.priority()).isEqualTo(TaskPriority.MEDIUM);
        assertThat(dto.position()).isEqualTo(3072.0);
        ArgumentCaptor<Task> saved = ArgumentCaptor.forClass(Task.class);
        verify(tasks).save(saved.capture());
        assertThat(saved.getValue().getPosition()).isEqualTo(3072.0);
        verify(activity).save(any(TaskActivity.class));
        ArgumentCaptor<RealtimeEvent> event = ArgumentCaptor.forClass(RealtimeEvent.class);
        verify(publisher).publishToWorkspaceTopic(event.capture(), eq("tasks"));
        assertThat(event.getValue().eventType()).isEqualTo("TASK_CREATED");
    }

    @Test
    void createTaskRejectsViewerAndNonMemberAssignee() {
        mockMembership(viewer, WorkspaceRole.VIEWER);
        assertThatThrownBy(() -> service.createTask(viewer.getId(), workspace.getId(),
                "Nope", null, null, null, null))
                .isInstanceOf(ForbiddenException.class);

        mockMembership(member, WorkspaceRole.MEMBER);
        UUID outsiderId = UUID.randomUUID();
        when(members.existsByWorkspaceIdAndUserId(workspace.getId(), outsiderId)).thenReturn(false);
        assertThatThrownBy(() -> service.createTask(member.getId(), workspace.getId(),
                "Nope", null, null, outsiderId, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("member of the workspace");
    }

    @Test
    void updateTaskRejectsStaleVersion() {
        when(tasks.findById(task.getId())).thenReturn(Optional.of(task));
        mockMembership(member, WorkspaceRole.MEMBER);

        assertThatThrownBy(() -> service.updateTask(member.getId(), task.getId(), 2L,
                null, null, null, null, null, false, null, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("changed by someone else");
        verify(tasks, never()).save(any());
    }

    @Test
    void updateTaskMoveAppendsToNewColumnAndLogsMoved() {
        when(tasks.findById(task.getId())).thenReturn(Optional.of(task));
        mockMembership(member, WorkspaceRole.MEMBER);
        when(tasks.maxPositionInStatus(workspace.getId(), TaskStatus.IN_PROGRESS)).thenReturn(null);
        when(tasks.save(any(Task.class))).thenAnswer(inv -> inv.getArgument(0));

        TaskService.TaskDto dto = service.updateTask(member.getId(), task.getId(), 3L,
                null, null, TaskStatus.IN_PROGRESS, null, null, false, null, null);

        assertThat(dto.status()).isEqualTo(TaskStatus.IN_PROGRESS);
        assertThat(dto.position()).isEqualTo(Task.POSITION_STEP);
        ArgumentCaptor<TaskActivity> logged = ArgumentCaptor.forClass(TaskActivity.class);
        verify(activity).save(logged.capture());
        assertThat(logged.getValue().getAction()).isEqualTo(TaskActivity.MOVED);
        assertThat(logged.getValue().getDetails()).containsEntry("from", "TODO");
        assertThat(logged.getValue().getDetails()).containsEntry("to", "IN_PROGRESS");
        ArgumentCaptor<RealtimeEvent> event = ArgumentCaptor.forClass(RealtimeEvent.class);
        verify(publisher).publishToWorkspaceTopic(event.capture(), eq("tasks"));
        assertThat(event.getValue().eventType()).isEqualTo("TASK_UPDATED");
    }

    @Test
    void updateTaskAssignLogsAssigned() {
        when(tasks.findById(task.getId())).thenReturn(Optional.of(task));
        mockMembership(member, WorkspaceRole.MEMBER);
        when(members.existsByWorkspaceIdAndUserId(workspace.getId(), member.getId())).thenReturn(true);
        when(users.findById(member.getId())).thenReturn(Optional.of(member));
        when(tasks.save(any(Task.class))).thenAnswer(inv -> inv.getArgument(0));

        TaskService.TaskDto dto = service.updateTask(member.getId(), task.getId(), 3L,
                null, null, null, null, member.getId(), false, null, null);

        assertThat(dto.assigneeId()).isEqualTo(member.getId());
        ArgumentCaptor<TaskActivity> logged = ArgumentCaptor.forClass(TaskActivity.class);
        verify(activity).save(logged.capture());
        assertThat(logged.getValue().getAction()).isEqualTo(TaskActivity.ASSIGNED);
    }

    @Test
    void deleteTaskOnlyCreatorOrAdmin() {
        when(tasks.findById(task.getId())).thenReturn(Optional.of(task));
        mockMembership(member, WorkspaceRole.MEMBER);
        assertThatThrownBy(() -> service.deleteTask(member.getId(), task.getId()))
                .isInstanceOf(ForbiddenException.class);
        verify(tasks, never()).delete(any());

        mockMembership(owner, WorkspaceRole.OWNER);
        service.deleteTask(owner.getId(), task.getId());
        verify(tasks).delete(task);
        ArgumentCaptor<RealtimeEvent> event = ArgumentCaptor.forClass(RealtimeEvent.class);
        verify(publisher).publishToWorkspaceTopic(event.capture(), eq("tasks"));
        assertThat(event.getValue().eventType()).isEqualTo("TASK_DELETED");
    }

    @Test
    void updateTaskOnUnknownTaskIs404() {
        when(tasks.findById(any())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.updateTask(member.getId(), UUID.randomUUID(), 0L,
                null, null, null, null, null, false, null, null))
                .isInstanceOf(NotFoundException.class);
    }
}
