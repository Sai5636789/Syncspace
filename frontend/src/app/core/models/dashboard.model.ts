/** Dashboard metrics. Shapes follow the dashboard contract in docs/api-contracts.md. */

import { TaskStatus } from './task.model';

export interface ActivityEntry {
  id: string;
  taskId: string;
  taskTitle: string;
  actorId: string | null;
  actorDisplayName: string | null;
  action: string;
  details: Record<string, unknown> | null;
  createdAt: string;
}

export interface DashboardStats {
  workspaceId: string;
  memberCount: number;
  onlineCount: number;
  documentCount: number;
  activeDocumentCount: number;
  tasksByStatus: Record<TaskStatus, number>;
  completedTasks: number;
  pendingTasks: number;
  recentActivity: ActivityEntry[];
}
