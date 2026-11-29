-- V4__tasks.sql — SyncSpace Kanban tasks and task activity.
-- Conventions: UUID primary keys, created_at/updated_at timestamps,
-- foreign keys with explicit ON DELETE behavior, optimistic-locking
-- version counter on tasks (concurrent moves/edits resolve by 409).
-- position is fractional ordering within a status column: new tasks
-- append at max(position) + 1024, drags insert at the midpoint between
-- neighbours, so reordering never rewrites the whole column.

-- --------------------------------------------------------------------- tasks
CREATE TABLE tasks (
    id            UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id  UUID NOT NULL REFERENCES workspaces (id) ON DELETE CASCADE,
    title         VARCHAR(200) NOT NULL,
    description   TEXT,
    status        VARCHAR(20) NOT NULL CHECK (status IN ('TODO', 'IN_PROGRESS', 'IN_REVIEW', 'COMPLETED')),
    priority      VARCHAR(20) NOT NULL DEFAULT 'MEDIUM' CHECK (priority IN ('LOW', 'MEDIUM', 'HIGH', 'URGENT')),
    assignee_id   UUID REFERENCES users (id) ON DELETE SET NULL,
    created_by_id UUID REFERENCES users (id) ON DELETE SET NULL,
    due_date      DATE,
    position      DOUBLE PRECISION NOT NULL,
    version       BIGINT NOT NULL DEFAULT 0,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_tasks_workspace_status_position ON tasks (workspace_id, status, position);
CREATE INDEX idx_tasks_assignee_status ON tasks (assignee_id, status);

-- -------------------------------------------------------------- task_activity
-- Append-only audit of task changes, used by the dashboard's recent
-- activity feed. details is a small JSON object (e.g. {"from":"TODO",
-- "to":"IN_PROGRESS"} or {"assigneeId":"..."}); never updated or deleted
-- except by cascade when the task goes.
CREATE TABLE task_activity (
    id         UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    task_id    UUID NOT NULL REFERENCES tasks (id) ON DELETE CASCADE,
    actor_id   UUID REFERENCES users (id) ON DELETE SET NULL,
    action     VARCHAR(40) NOT NULL,
    details    JSONB,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_task_activity_task_created ON task_activity (task_id, created_at DESC);
