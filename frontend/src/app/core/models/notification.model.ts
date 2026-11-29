/** Notification types. Shapes follow the notifications contract in docs/api-contracts.md. */

export type NotificationType =
  | 'INVITATION'
  | 'TASK_ASSIGNED'
  | 'TASK_STATUS'
  | 'MENTION'
  | 'DOCUMENT_SHARED';

export interface AppNotification {
  id: string;
  userId: string;
  workspaceId: string | null;
  type: NotificationType;
  title: string;
  body: string | null;
  resourceId: string | null;
  readAt: string | null;
  createdAt: string;
}

/** Payload of NOTIFICATION_CREATED envelopes on /user/queue/notifications. */
export interface NotificationCreatedPayload {
  notification: AppNotification;
}
