-- V5__notifications.sql — SyncSpace notifications.
-- Conventions: UUID primary keys, created_at timestamps, foreign keys
-- with explicit ON DELETE behavior. A notification is a durable row in
-- PostgreSQL first; the WebSocket delivery (NOTIFICATION_CREATED on
-- /user/queue/notifications) is a live hint that the client can always
-- recover from GET /notifications. read_at null means unread.

-- -------------------------------------------------------------- notifications
CREATE TABLE notifications (
    id            UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id       UUID NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    workspace_id  UUID REFERENCES workspaces (id) ON DELETE CASCADE,
    type          VARCHAR(40) NOT NULL CHECK (type IN ('INVITATION', 'TASK_ASSIGNED', 'TASK_STATUS', 'MENTION', 'DOCUMENT_SHARED')),
    title         VARCHAR(200) NOT NULL,
    body          TEXT,
    resource_id   UUID,
    read_at       TIMESTAMPTZ,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_notifications_user_read_created ON notifications (user_id, read_at, created_at DESC);
CREATE INDEX idx_notifications_workspace ON notifications (workspace_id, created_at DESC);
