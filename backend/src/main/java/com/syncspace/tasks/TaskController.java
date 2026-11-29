package com.syncspace.tasks;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Kanban task endpoints. Membership, roles, and workspace isolation are
 * enforced in {@link TaskService}; live board updates arrive over STOMP on
 * {@code /topic/workspaces/{id}/tasks} (see websocket-events.md).
 */
@RestController
@RequestMapping("/api/v1")
public class TaskController {

    private final TaskService taskService;

    public TaskController(TaskService taskService) {
        this.taskService = taskService;
    }

    @GetMapping("/workspaces/{workspaceId}/tasks")
    public List<TaskService.TaskDto> listTasks(
            @AuthenticationPrincipal UUID userId,
            @PathVariable UUID workspaceId) {
        return taskService.listTasks(userId, workspaceId);
    }

    @PostMapping("/workspaces/{workspaceId}/tasks")
    @ResponseStatus(HttpStatus.CREATED)
    public TaskService.TaskDto createTask(
            @AuthenticationPrincipal UUID userId,
            @PathVariable UUID workspaceId,
            @Valid @RequestBody CreateTaskRequest request) {
        return taskService.createTask(userId, workspaceId, request.title(),
                request.description(), request.priority(), request.assigneeId(),
                request.dueDate());
    }

    @PutMapping("/tasks/{taskId}")
    public TaskService.TaskDto updateTask(
            @AuthenticationPrincipal UUID userId,
            @PathVariable UUID taskId,
            @Valid @RequestBody UpdateTaskRequest request) {
        return taskService.updateTask(userId, taskId, request.version(), request.title(),
                request.description(), request.status(), request.priority(),
                request.assigneeId(), request.clearAssignee(), request.dueDate(),
                request.position());
    }

    @DeleteMapping("/tasks/{taskId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteTask(
            @AuthenticationPrincipal UUID userId,
            @PathVariable UUID taskId) {
        taskService.deleteTask(userId, taskId);
    }

    public record CreateTaskRequest(
            @NotBlank @Size(max = TaskService.MAX_TITLE_LENGTH) String title,
            @Size(max = TaskService.MAX_DESCRIPTION_LENGTH) String description,
            TaskPriority priority,
            UUID assigneeId,
            LocalDate dueDate) {
    }

    /**
     * Full update. {@code version} is required and must match the stored
     * version (stale → 409). Null {@code title}, {@code status}, or
     * {@code priority} keeps the current value; null {@code description} or
     * {@code dueDate} clears the field. {@code assigneeId} reassigns;
     * {@code clearAssignee} (with no assigneeId) unassigns. A status change
     * without {@code position} appends to the end of the new column.
     */
    public record UpdateTaskRequest(
            @NotNull Long version,
            @Size(max = TaskService.MAX_TITLE_LENGTH) String title,
            @Size(max = TaskService.MAX_DESCRIPTION_LENGTH) String description,
            TaskStatus status,
            TaskPriority priority,
            UUID assigneeId,
            boolean clearAssignee,
            LocalDate dueDate,
            Double position) {
    }
}
