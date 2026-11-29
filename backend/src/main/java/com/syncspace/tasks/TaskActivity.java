package com.syncspace.tasks;

import com.syncspace.auth.User;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Append-only audit of one task change, feeding the dashboard's recent
 * activity feed. {@code details} is a small JSON object, e.g.
 * {@code {"from":"TODO","to":"IN_PROGRESS"}} or
 * {@code {"assigneeId":"…"}}. Rows are never updated or deleted except by
 * cascade when the task goes.
 */
@Entity
@Table(name = "task_activity")
public class TaskActivity {

    /** Activity actions. */
    public static final String CREATED = "CREATED";
    public static final String UPDATED = "UPDATED";
    public static final String MOVED = "MOVED";
    public static final String ASSIGNED = "ASSIGNED";
    public static final String DELETED = "DELETED";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "task_id", nullable = false)
    private Task task;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "actor_id")
    private User actor;

    @Column(nullable = false, length = 40)
    private String action;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private Map<String, Object> details;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected TaskActivity() {
    }

    public TaskActivity(Task task, User actor, String action, Map<String, Object> details) {
        this.task = task;
        this.actor = actor;
        this.action = action;
        this.details = details;
    }

    public UUID getId() {
        return id;
    }

    public Task getTask() {
        return task;
    }

    public User getActor() {
        return actor;
    }

    public String getAction() {
        return action;
    }

    public Map<String, Object> getDetails() {
        return details;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
