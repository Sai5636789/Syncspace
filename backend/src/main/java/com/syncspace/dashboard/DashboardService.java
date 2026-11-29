package com.syncspace.dashboard;

import com.syncspace.common.NotFoundException;
import com.syncspace.documents.DocumentRepository;
import com.syncspace.presence.PresenceService;
import com.syncspace.tasks.TaskActivity;
import com.syncspace.tasks.TaskRepository;
import com.syncspace.tasks.TaskStatus;
import com.syncspace.workspace.WorkspaceMemberRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Workspace dashboard metrics. Every number comes from persisted data —
 * nothing is invented or estimated. "Active documents" means documents
 * updated in the last 7 days; "online" is the live presence snapshot;
 * recent activity is the task-activity log, newest first.
 */
@Service
public class DashboardService {

    /** A document counts as active when updated inside this window. */
    public static final Duration ACTIVE_DOCUMENT_WINDOW = Duration.ofDays(7);

    /** Recent-activity entries returned. */
    public static final int RECENT_ACTIVITY_LIMIT = 10;

    private final WorkspaceMemberRepository members;
    private final PresenceService presence;
    private final DocumentRepository documents;
    private final TaskRepository tasks;

    public DashboardService(
            WorkspaceMemberRepository members,
            PresenceService presence,
            DocumentRepository documents,
            TaskRepository tasks) {
        this.members = members;
        this.presence = presence;
        this.documents = documents;
        this.tasks = tasks;
    }

    @Transactional(readOnly = true)
    public DashboardDto getDashboard(UUID userId, UUID workspaceId) {
        if (!members.existsByWorkspaceIdAndUserId(workspaceId, userId)) {
            throw new NotFoundException("Workspace not found");
        }
        long memberCount = members.countByWorkspaceId(workspaceId);
        long onlineCount = presence.listPresence(userId, workspaceId).stream()
                .filter(member -> "online".equals(member.status()))
                .count();
        long documentCount = documents.countByWorkspaceId(workspaceId);
        long activeDocumentCount = documents.countByWorkspaceIdAndUpdatedAtAfter(
                workspaceId, Instant.now().minus(ACTIVE_DOCUMENT_WINDOW));
        Map<TaskStatus, Long> byStatus = Map.of(
                TaskStatus.TODO, tasks.countByWorkspaceIdAndStatus(workspaceId, TaskStatus.TODO),
                TaskStatus.IN_PROGRESS, tasks.countByWorkspaceIdAndStatus(workspaceId, TaskStatus.IN_PROGRESS),
                TaskStatus.IN_REVIEW, tasks.countByWorkspaceIdAndStatus(workspaceId, TaskStatus.IN_REVIEW),
                TaskStatus.COMPLETED, tasks.countByWorkspaceIdAndStatus(workspaceId, TaskStatus.COMPLETED));
        long completedTasks = byStatus.get(TaskStatus.COMPLETED);
        long pendingTasks = byStatus.values().stream().mapToLong(Long::longValue).sum() - completedTasks;
        List<ActivityDto> recentActivity = tasks.recentActivity(
                        workspaceId, PageRequest.of(0, RECENT_ACTIVITY_LIMIT)).stream()
                .map(this::toActivityDto)
                .toList();
        return new DashboardDto(workspaceId, memberCount, onlineCount, documentCount,
                activeDocumentCount, byStatus, completedTasks, pendingTasks, recentActivity);
    }

    private ActivityDto toActivityDto(TaskActivity row) {
        return new ActivityDto(
                row.getId(),
                row.getTask().getId(),
                row.getTask().getTitle(),
                row.getActor() == null ? null : row.getActor().getId(),
                row.getActor() == null ? null : row.getActor().getDisplayName(),
                row.getAction(),
                row.getDetails(),
                row.getCreatedAt());
    }

    public record DashboardDto(UUID workspaceId, long memberCount, long onlineCount,
                               long documentCount, long activeDocumentCount,
                               Map<TaskStatus, Long> tasksByStatus,
                               long completedTasks, long pendingTasks,
                               List<ActivityDto> recentActivity) {
    }

    public record ActivityDto(UUID id, UUID taskId, String taskTitle,
                              UUID actorId, String actorDisplayName, String action,
                              Map<String, Object> details, Instant createdAt) {
    }
}
