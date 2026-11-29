package com.syncspace.tasks;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.syncspace.auth.User;
import com.syncspace.auth.UserRepository;
import com.syncspace.common.ForbiddenException;
import com.syncspace.common.NotFoundException;
import com.syncspace.notifications.Notification;
import com.syncspace.notifications.NotificationService;
import com.syncspace.realtime.RealtimeEvent;
import com.syncspace.realtime.RealtimeEventPublisher;
import com.syncspace.workspace.Workspace;
import com.syncspace.workspace.WorkspaceMember;
import com.syncspace.workspace.WorkspaceMemberRepository;
import com.syncspace.workspace.WorkspaceRole;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Kanban tasks. Every operation first proves the caller is a member of the
 * owning workspace; non-members get 404 (existence is not leaked) and
 * VIEWER members get 403 on writes.
 *
 * <p>Concurrent edits are resolved with optimistic locking: a PUT must
 * carry the task's current {@code version}; a stale version is rejected
 * with 409. The JPA {@code @Version} column is the backstop for a race
 * that slips past the explicit check. Task events are broadcast only
 * after the database commit, and every change is written to
 * {@code task_activity} for the dashboard's recent-activity feed.
 */
@Service
public class TaskService {

    /** Maximum task title length, enforced by Bean Validation as well. */
    public static final int MAX_TITLE_LENGTH = 200;

    /** Maximum task description length, enforced by Bean Validation as well. */
    public static final int MAX_DESCRIPTION_LENGTH = 5_000;

    private final TaskRepository tasks;
    private final TaskActivityRepository activity;
    private final WorkspaceMemberRepository members;
    private final UserRepository users;
    private final NotificationService notificationService;
    private final RealtimeEventPublisher publisher;
    private final ObjectMapper objectMapper;

    public TaskService(
            TaskRepository tasks,
            TaskActivityRepository activity,
            WorkspaceMemberRepository members,
            UserRepository users,
            NotificationService notificationService,
            RealtimeEventPublisher publisher,
            ObjectMapper objectMapper) {
        this.tasks = tasks;
        this.activity = activity;
        this.members = members;
        this.users = users;
        this.notificationService = notificationService;
        this.publisher = publisher;
        this.objectMapper = objectMapper;
    }

    @Transactional(readOnly = true)
    public List<TaskDto> listTasks(UUID userId, UUID workspaceId) {
        requireMembership(workspaceId, userId);
        return tasks.findByWorkspaceIdOrderByStatusAscPositionAsc(workspaceId).stream()
                .map(this::toDto)
                .toList();
    }

    @Transactional
    public TaskDto createTask(UUID userId, UUID workspaceId, String title, String description,
                              TaskPriority priority, UUID assigneeId, LocalDate dueDate) {
        WorkspaceMember membership = requireRole(workspaceId, userId, WorkspaceRole.MEMBER);
        User assignee = assigneeId == null ? null : requireMemberUser(workspaceId, assigneeId);
        double position = nextPosition(workspaceId, TaskStatus.TODO);
        Task task = new Task(membership.getWorkspace(), title.trim(), membership.getUser(), position);
        if (description != null) {
            task.setDescription(description.trim());
        }
        task.setPriority(priority == null ? TaskPriority.MEDIUM : priority);
        task.setAssignee(assignee);
        task.setDueDate(dueDate);
        Task saved = tasks.save(task);
        activity.save(new TaskActivity(saved, membership.getUser(), TaskActivity.CREATED, Map.of()));
        if (assignee != null && !assignee.getId().equals(userId)) {
            notificationService.notify(assignee, membership.getWorkspace(),
                    Notification.Type.TASK_ASSIGNED,
                    "Task assigned to you",
                    membership.getUser().getDisplayName() + " assigned you \"" + saved.getTitle() + "\"",
                    saved.getId(), userId);
        }
        TaskDto dto = toDto(saved);
        publishAfterCommit(RealtimeEvent.create("TASK_CREATED", workspaceId,
                saved.getId(), userId, saved.getVersion(), Map.of("task", toPayloadMap(dto))), "tasks");
        return dto;
    }

    /**
     * Full update. Null fields keep their current value, except
     * {@code description}, {@code dueDate}, and {@code assigneeId}, where
     * null clears the field. A status change without an explicit position
     * appends the task to the end of the new column. The caller's
     * {@code version} must match the stored version or the update is
     * rejected with 409.
     */
    @Transactional
    public TaskDto updateTask(UUID userId, UUID taskId, Long version, String title,
                              String description, TaskStatus status, TaskPriority priority,
                              UUID assigneeId, boolean clearAssignee, LocalDate dueDate,
                              Double position) {
        Task task = requireTask(taskId);
        WorkspaceMember membership = requireRole(task.getWorkspace().getId(), userId, WorkspaceRole.MEMBER);
        if (version == null || version != task.getVersion()) {
            throw new IllegalStateException(
                    "This task was changed by someone else — reload it and try again");
        }
        TaskStatus oldStatus = task.getStatus();
        UUID oldAssigneeId = task.getAssignee() == null ? null : task.getAssignee().getId();

        if (title != null) {
            task.setTitle(title.trim());
        }
        // Description and due date are nullable-clearable: a null here
        // means "clear", so the controller sends the current value when
        // the caller did not intend to change them.
        task.setDescription(description == null ? null : description.trim());
        task.setDueDate(dueDate);
        if (status != null) {
            task.setStatus(status);
        }
        if (priority != null) {
            task.setPriority(priority);
        }
        if (clearAssignee) {
            task.setAssignee(null);
        } else if (assigneeId != null) {
            task.setAssignee(requireMemberUser(task.getWorkspace().getId(), assigneeId));
        }
        if (position != null) {
            task.setPosition(position);
        } else if (status != null && status != oldStatus) {
            task.setPosition(nextPosition(task.getWorkspace().getId(), status));
        }

        Task saved = tasks.save(task);
        String action = status != null && status != oldStatus
                ? TaskActivity.MOVED
                : !Objects.equals(assigneeId, oldAssigneeId) || clearAssignee
                        ? TaskActivity.ASSIGNED
                        : TaskActivity.UPDATED;
        Map<String, Object> details;
        if (TaskActivity.MOVED.equals(action)) {
            details = Map.of("from", oldStatus.name(), "to", saved.getStatus().name());
        } else if (TaskActivity.ASSIGNED.equals(action)) {
            // Map.of rejects null values; an unassign has no assignee id.
            details = saved.getAssignee() == null
                    ? Map.of()
                    : Map.of("assigneeId", saved.getAssignee().getId().toString());
        } else {
            details = Map.of();
        }
        activity.save(new TaskActivity(saved, membership.getUser(), action, details));
        UUID newAssigneeId = saved.getAssignee() == null ? null : saved.getAssignee().getId();
        boolean assigneeChanged = !Objects.equals(newAssigneeId, oldAssigneeId);
        if (assigneeChanged && saved.getAssignee() != null && !newAssigneeId.equals(userId)) {
            notificationService.notify(saved.getAssignee(), saved.getWorkspace(),
                    Notification.Type.TASK_ASSIGNED,
                    "Task assigned to you",
                    membership.getUser().getDisplayName() + " assigned you \"" + saved.getTitle() + "\"",
                    saved.getId(), userId);
        } else if (status != null && status != oldStatus
                && saved.getAssignee() != null && !newAssigneeId.equals(userId)) {
            notificationService.notify(saved.getAssignee(), saved.getWorkspace(),
                    Notification.Type.TASK_STATUS,
                    "Task moved to " + saved.getStatus().name().replace('_', ' '),
                    membership.getUser().getDisplayName() + " moved \"" + saved.getTitle()
                            + "\" from " + oldStatus.name().replace('_', ' ')
                            + " to " + saved.getStatus().name().replace('_', ' '),
                    saved.getId(), userId);
        }
        TaskDto dto = toDto(saved);
        publishAfterCommit(RealtimeEvent.create("TASK_UPDATED", saved.getWorkspace().getId(),
                saved.getId(), userId, saved.getVersion(), Map.of("task", toPayloadMap(dto))), "tasks");
        return dto;
    }

    @Transactional
    public void deleteTask(UUID userId, UUID taskId) {
        Task task = requireTask(taskId);
        WorkspaceMember membership = requireMembership(task.getWorkspace().getId(), userId);
        boolean isCreator = task.getCreatedBy() != null
                && task.getCreatedBy().getId().equals(userId);
        if (!isCreator && !membership.getRole().atLeast(WorkspaceRole.ADMIN)) {
            throw new ForbiddenException("Only the task creator or an admin can delete this task");
        }
        // No DELETED activity row: task_activity cascades with the task,
        // so the row would vanish with it. The broadcast is the record
        // clients need.
        UUID workspaceId = task.getWorkspace().getId();
        tasks.delete(task);
        publishAfterCommit(RealtimeEvent.create("TASK_DELETED", workspaceId,
                taskId, userId, 1, Map.of("taskId", taskId.toString())), "tasks");
    }

    // -- helpers -----------------------------------------------------------

    /** Next append position in a status column: max + step, or step when empty. */
    private double nextPosition(UUID workspaceId, TaskStatus status) {
        Double max = tasks.maxPositionInStatus(workspaceId, status);
        return (max == null ? 0.0 : max) + Task.POSITION_STEP;
    }

    private User requireMemberUser(UUID workspaceId, UUID assigneeId) {
        if (!members.existsByWorkspaceIdAndUserId(workspaceId, assigneeId)) {
            throw new IllegalArgumentException("The assignee must be a member of the workspace");
        }
        return users.findById(assigneeId)
                .orElseThrow(() -> new NotFoundException("User not found"));
    }

    private WorkspaceMember requireMembership(UUID workspaceId, UUID userId) {
        return members.findByWorkspaceIdAndUserId(workspaceId, userId)
                .orElseThrow(() -> new NotFoundException("Workspace not found"));
    }

    private WorkspaceMember requireRole(UUID workspaceId, UUID userId, WorkspaceRole minimum) {
        WorkspaceMember membership = requireMembership(workspaceId, userId);
        if (!membership.getRole().atLeast(minimum)) {
            throw new ForbiddenException("This action requires the " + minimum + " role or higher");
        }
        return membership;
    }

    private Task requireTask(UUID taskId) {
        return tasks.findById(taskId)
                .orElseThrow(() -> new NotFoundException("Task not found"));
    }

    /**
     * Broadcasts only after the surrounding transaction commits, so clients
     * never receive an event for a row that rolled back. With no active
     * transaction (e.g. a direct service call in a unit test) the event is
     * published immediately — there is nothing to wait for.
     */
    private void publishAfterCommit(RealtimeEvent event, String topicSuffix) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    publisher.publishToWorkspaceTopic(event, topicSuffix);
                }
            });
        } else {
            publisher.publishToWorkspaceTopic(event, topicSuffix);
        }
    }

    private Map<String, Object> toPayloadMap(TaskDto dto) {
        @SuppressWarnings("unchecked")
        Map<String, Object> map = objectMapper.convertValue(dto, Map.class);
        return map;
    }

    private TaskDto toDto(Task task) {
        return new TaskDto(
                task.getId(), task.getWorkspace().getId(), task.getTitle(),
                task.getDescription(), task.getStatus(), task.getPriority(),
                task.getAssignee() == null ? null : task.getAssignee().getId(),
                task.getAssignee() == null ? null : task.getAssignee().getDisplayName(),
                task.getCreatedBy() == null ? null : task.getCreatedBy().getId(),
                task.getDueDate(), task.getPosition(), task.getVersion(),
                task.getCreatedAt(), task.getUpdatedAt());
    }

    public record TaskDto(UUID id, UUID workspaceId, String title, String description,
                          TaskStatus status, TaskPriority priority,
                          UUID assigneeId, String assigneeDisplayName, UUID createdById,
                          LocalDate dueDate, double position, long version,
                          Instant createdAt, Instant updatedAt) {
    }
}
