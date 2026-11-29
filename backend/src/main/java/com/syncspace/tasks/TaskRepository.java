package com.syncspace.tasks;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.UUID;

/** Tasks of one workspace, ordered by column then position. */
public interface TaskRepository extends JpaRepository<Task, UUID> {

    List<Task> findByWorkspaceIdOrderByStatusAscPositionAsc(UUID workspaceId);

    /** Highest position currently in a status column, for appends. */
    @Query("SELECT MAX(t.position) FROM Task t WHERE t.workspace.id = :workspaceId AND t.status = :status")
    Double maxPositionInStatus(UUID workspaceId, TaskStatus status);

    long countByWorkspaceIdAndStatus(UUID workspaceId, TaskStatus status);

    long countByWorkspaceId(UUID workspaceId);

    /** Recent activity feed input: latest activity rows of this workspace's tasks. */
    @Query("SELECT a FROM TaskActivity a WHERE a.task.workspace.id = :workspaceId ORDER BY a.createdAt DESC, a.id DESC")
    List<TaskActivity> recentActivity(UUID workspaceId, org.springframework.data.domain.Pageable pageable);
}
