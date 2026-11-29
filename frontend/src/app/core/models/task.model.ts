/** Kanban task types. Shapes follow the tasks contract in docs/api-contracts.md. */

export type TaskStatus = 'TODO' | 'IN_PROGRESS' | 'IN_REVIEW' | 'COMPLETED';

export type TaskPriority = 'LOW' | 'MEDIUM' | 'HIGH' | 'URGENT';

export interface Task {
  id: string;
  workspaceId: string;
  title: string;
  description: string | null;
  status: TaskStatus;
  priority: TaskPriority;
  assigneeId: string | null;
  assigneeDisplayName: string | null;
  createdById: string | null;
  /** ISO date (yyyy-MM-dd) or null. */
  dueDate: string | null;
  position: number;
  /** Optimistic-locking version; every PUT must carry the current one. */
  version: number;
  createdAt: string;
  updatedAt: string;
}

export interface CreateTaskRequest {
  title: string;
  description?: string | null;
  priority?: TaskPriority;
  assigneeId?: string | null;
  dueDate?: string | null;
}

export interface UpdateTaskRequest {
  version: number;
  title?: string | null;
  description?: string | null;
  status?: TaskStatus;
  priority?: TaskPriority;
  assigneeId?: string | null;
  clearAssignee?: boolean;
  dueDate?: string | null;
  position?: number;
}

/** The four board columns, in display order. */
export const TASK_COLUMNS: { status: TaskStatus; label: string }[] = [
  { status: 'TODO', label: 'To Do' },
  { status: 'IN_PROGRESS', label: 'In Progress' },
  { status: 'IN_REVIEW', label: 'In Review' },
  { status: 'COMPLETED', label: 'Completed' },
];

/** Payload of TASK_CREATED / TASK_UPDATED envelopes. */
export interface TaskEventPayload {
  task: Task;
}

/** Payload of TASK_DELETED envelopes. */
export interface TaskDeletedPayload {
  taskId: string;
}
