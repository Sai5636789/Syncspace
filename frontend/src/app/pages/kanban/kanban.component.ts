import { CdkDragDrop, DragDropModule } from '@angular/cdk/drag-drop';
import { Component, OnDestroy, OnInit, computed, inject, signal } from '@angular/core';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { MatDialog, MatDialogModule } from '@angular/material/dialog';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { Subscription } from 'rxjs';
import { ChatStompService } from '../../core/services/chat-stomp.service';
import { TaskService } from '../../core/services/task.service';
import { WorkspaceMember, WorkspaceService } from '../../core/services/workspace.service';
import { WsEnvelope } from '../../core/models/chat.model';
import {
  TASK_COLUMNS,
  Task,
  TaskDeletedPayload,
  TaskEventPayload,
  TaskPriority,
  TaskStatus,
} from '../../core/models/task.model';
import { TaskDialogComponent, TaskDialogResult } from './task-dialog.component';

/** Spacing used when a task lands at the end of a column. */
export const KANBAN_POSITION_STEP = 1024;

/**
 * Position for a drop at `index` in a column that does NOT yet contain the
 * dragged task (its neighbours are the tasks it will land between).
 * Midpoints between neighbours, or a step beyond the last / before the
 * first task.
 */
export function positionForDrop(column: Task[], index: number): number {
  const prev = index > 0 ? column[index - 1] : undefined;
  const next = column[index] ?? undefined;
  if (prev && next) {
    return (prev.position + next.position) / 2;
  }
  if (prev) {
    return prev.position + KANBAN_POSITION_STEP;
  }
  if (next) {
    return next.position > KANBAN_POSITION_STEP ? next.position - KANBAN_POSITION_STEP : next.position / 2;
  }
  return KANBAN_POSITION_STEP;
}

/**
 * Kanban board: four columns (To Do / In Progress / In Review /
 * Completed) with CDK drag-and-drop, live TASK_* updates over STOMP, and
 * create/edit/delete through the task API. A stale-version PUT (409)
 * means someone else changed the task first — the board reloads from
 * REST and says so, instead of silently overwriting their change.
 */
@Component({
  selector: 'app-kanban',
  imports: [
    RouterLink,
    ReactiveFormsModule,
    DragDropModule,
    MatButtonModule,
    MatCardModule,
    MatDialogModule,
    MatFormFieldModule,
    MatInputModule,
    MatSelectModule,
  ],
  templateUrl: './kanban.component.html',
  styleUrl: './kanban.component.scss',
})
export class KanbanComponent implements OnInit, OnDestroy {
  private readonly route = inject(ActivatedRoute);
  private readonly tasksApi = inject(TaskService);
  private readonly workspaces = inject(WorkspaceService);
  private readonly stomp = inject(ChatStompService);
  private readonly dialog = inject(MatDialog);
  private readonly fb = inject(FormBuilder);

  protected readonly columns = TASK_COLUMNS;
  protected readonly priorities: TaskPriority[] = ['LOW', 'MEDIUM', 'HIGH', 'URGENT'];
  protected readonly workspaceId = signal<string>('');
  protected readonly tasks = signal<Task[]>([]);
  protected readonly members = signal<WorkspaceMember[]>([]);
  protected readonly loading = signal(true);
  protected readonly error = signal<string | null>(null);
  protected readonly notice = signal<string | null>(null);
  protected readonly creating = signal(false);

  protected readonly createForm = this.fb.nonNullable.group({
    title: ['', [Validators.required, Validators.maxLength(200)]],
    priority: ['MEDIUM' as TaskPriority],
    assigneeId: [''],
    dueDate: [''],
  });

  private subscriptions = new Subscription();

  /** Tasks grouped per column, each sorted by position. */
  protected readonly board = computed(() => {
    const byStatus = new Map<TaskStatus, Task[]>();
    for (const column of TASK_COLUMNS) {
      byStatus.set(column.status, []);
    }
    for (const task of this.tasks()) {
      byStatus.get(task.status)?.push(task);
    }
    for (const list of byStatus.values()) {
      list.sort((a, b) => a.position - b.position);
    }
    return byStatus;
  });

  ngOnInit(): void {
    const workspaceId = this.route.snapshot.paramMap.get('id') ?? '';
    this.workspaceId.set(workspaceId);
    this.loadTasks();
    this.loadMembers();
    this.stomp.connect(workspaceId);
    this.subscriptions.add(
      this.stomp.taskEvents$.subscribe((envelope) => this.handleTaskEvent(envelope)),
    );
    // Missed events recover from REST after a reconnect.
    this.subscriptions.add(
      this.stomp.reconnected$.subscribe(() => this.loadTasks()),
    );
  }

  ngOnDestroy(): void {
    this.subscriptions.unsubscribe();
    this.stomp.disconnect();
  }

  protected tasksFor(status: TaskStatus): Task[] {
    return this.board().get(status) ?? [];
  }

  protected assigneeName(task: Task): string {
    return task.assigneeDisplayName ?? 'Unassigned';
  }

  protected isOverdue(task: Task): boolean {
    if (!task.dueDate || task.status === 'COMPLETED') {
      return false;
    }
    return task.dueDate < new Date().toISOString().slice(0, 10);
  }

  protected drop(event: CdkDragDrop<Task[]>, targetStatus: TaskStatus): void {
    const task = event.item.data as Task;
    const column = [...this.tasksFor(targetStatus)];
    // Neighbours are read from the column WITHOUT the dragged task, so
    // the position lands between the tasks it will sit between.
    const without = column.filter((candidate) => candidate.id !== task.id);
    const position = positionForDrop(without, event.currentIndex);
    if (task.status === targetStatus && task.position === position) {
      return;
    }
    const updated: Task = { ...task, status: targetStatus, position };
    this.applyLocalUpdate(updated);
    this.notice.set(null);
    this.tasksApi
      .updateTask(task.id, {
        version: task.version,
        status: targetStatus,
        position,
        description: task.description,
        dueDate: task.dueDate,
      })
      .subscribe({
        next: (saved) => this.applyLocalUpdate(saved),
        error: (err: { status?: number }) => this.handleSaveError(err, 'move'),
      });
  }

  protected createTask(): void {
    if (this.createForm.invalid) {
      return;
    }
    const { title, priority, assigneeId, dueDate } = this.createForm.getRawValue();
    this.creating.set(true);
    this.tasksApi
      .createTask(this.workspaceId(), {
        title: title.trim(),
        priority,
        assigneeId: assigneeId || null,
        dueDate: dueDate || null,
      })
      .subscribe({
        next: (task) => {
          // The TASK_CREATED broadcast for this task can arrive before the
          // POST response; applyLocalUpdate dedupes by id so the task is
          // never added twice (a blind append duplicated the card).
          this.applyLocalUpdate(task);
          this.createForm.reset({ title: '', priority: 'MEDIUM', assigneeId: '', dueDate: '' });
          this.creating.set(false);
        },
        error: () => {
          this.error.set('Could not create the task. Please try again.');
          this.creating.set(false);
        },
      });
  }

  protected editTask(task: Task): void {
    const ref = this.dialog.open(TaskDialogComponent, {
      width: '480px',
      data: { task, members: this.members() },
    });
    ref.afterClosed().subscribe((result: TaskDialogResult | undefined) => {
      if (!result) {
        return;
      }
      if (result.action === 'delete') {
        this.deleteTask(task);
        return;
      }
      this.notice.set(null);
      this.tasksApi
        .updateTask(task.id, {
          version: task.version,
          title: result.title,
          description: result.description,
          status: result.status,
          priority: result.priority,
          assigneeId: result.assigneeId ?? undefined,
          clearAssignee: result.assigneeId === null,
          dueDate: result.dueDate,
        })
        .subscribe({
          next: (saved) => this.applyLocalUpdate(saved),
          error: (err: { status?: number }) => this.handleSaveError(err, 'save'),
        });
    });
  }

  private deleteTask(task: Task): void {
    this.tasksApi.deleteTask(task.id).subscribe({
      next: () => this.tasks.update((current) => current.filter((t) => t.id !== task.id)),
      error: (err: { status?: number }) => this.handleSaveError(err, 'delete'),
    });
  }

  private loadTasks(): void {
    this.loading.set(true);
    this.tasksApi.listTasks(this.workspaceId()).subscribe({
      next: (tasks) => {
        this.tasks.set(tasks);
        this.loading.set(false);
      },
      error: () => {
        this.error.set('Could not load the board. Please try again.');
        this.loading.set(false);
      },
    });
  }

  private loadMembers(): void {
    this.workspaces.listMembers(this.workspaceId()).subscribe({
      next: (members) => this.members.set(members),
      error: () => undefined,
    });
  }

  private handleTaskEvent(envelope: WsEnvelope): void {
    if (envelope.eventType === 'TASK_DELETED') {
      const payload = envelope.payload as TaskDeletedPayload;
      if (payload?.taskId) {
        this.tasks.update((current) => current.filter((t) => t.id !== payload.taskId));
      }
      return;
    }
    if (envelope.eventType !== 'TASK_CREATED' && envelope.eventType !== 'TASK_UPDATED') {
      return;
    }
    const payload = envelope.payload as TaskEventPayload;
    if (!payload?.task) {
      return;
    }
    this.applyLocalUpdate(payload.task);
  }

  /** Insert or replace a task in the local board state. */
  private applyLocalUpdate(task: Task): void {
    this.tasks.update((current) => {
      const exists = current.some((t) => t.id === task.id);
      if (!exists) {
        return [...current, task];
      }
      return current.map((t) => (t.id === task.id ? task : t));
    });
  }

  private handleSaveError(err: { status?: number }, action: string): void {
    if (err.status === 409) {
      // Someone else changed the task first: reload the real state and
      // say so, instead of overwriting their change.
      this.notice.set('That task was changed by someone else — the board was reloaded with the latest version.');
      this.loadTasks();
      return;
    }
    if (err.status === 403) {
      this.error.set(`You do not have permission to ${action} this task.`);
      return;
    }
    this.error.set(`Could not ${action} the task. Please try again.`);
    this.loadTasks();
  }
}
