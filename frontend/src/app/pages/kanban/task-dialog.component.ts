import { Component, inject } from '@angular/core';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { MAT_DIALOG_DATA, MatDialogModule, MatDialogRef } from '@angular/material/dialog';
import { MatButtonModule } from '@angular/material/button';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';
import { WorkspaceMember } from '../../core/services/workspace.service';
import { TASK_COLUMNS, Task, TaskPriority, TaskStatus } from '../../core/models/task.model';

export interface TaskDialogData {
  task: Task;
  members: WorkspaceMember[];
}

export type TaskDialogResult =
  | {
      action: 'save';
      title: string;
      description: string | null;
      status: TaskStatus;
      priority: TaskPriority;
      /** The chosen assignee, or null to unassign. */
      assigneeId: string | null;
      dueDate: string | null;
    }
  | { action: 'delete' };

/**
 * Edit-task dialog: title, description, status, priority, assignee, due
 * date, plus delete. The caller sends the result to the task API with
 * the task's current version; a 409 there means someone else changed it
 * first and the board reloads.
 */
@Component({
  selector: 'app-task-dialog',
  imports: [
    ReactiveFormsModule,
    MatButtonModule,
    MatDialogModule,
    MatFormFieldModule,
    MatInputModule,
    MatSelectModule,
  ],
  template: `
    <h2 mat-dialog-title>Edit task</h2>
    <mat-dialog-content>
      <form [formGroup]="form" class="dialog-form">
        <mat-form-field appearance="outline">
          <mat-label>Title</mat-label>
          <input matInput formControlName="title" />
        </mat-form-field>
        <mat-form-field appearance="outline">
          <mat-label>Description</mat-label>
          <textarea matInput formControlName="description" rows="3"></textarea>
        </mat-form-field>
        <mat-form-field appearance="outline">
          <mat-label>Status</mat-label>
          <mat-select formControlName="status">
            @for (column of columns; track column.status) {
              <mat-option [value]="column.status">{{ column.label }}</mat-option>
            }
          </mat-select>
        </mat-form-field>
        <mat-form-field appearance="outline">
          <mat-label>Priority</mat-label>
          <mat-select formControlName="priority">
            @for (priority of priorities; track priority) {
              <mat-option [value]="priority">{{ priority }}</mat-option>
            }
          </mat-select>
        </mat-form-field>
        <mat-form-field appearance="outline">
          <mat-label>Assignee</mat-label>
          <mat-select formControlName="assigneeId">
            <mat-option [value]="''">Unassigned</mat-option>
            @for (member of data.members; track member.userId) {
              <mat-option [value]="member.userId">{{ member.displayName }}</mat-option>
            }
          </mat-select>
        </mat-form-field>
        <mat-form-field appearance="outline">
          <mat-label>Due date</mat-label>
          <input matInput type="date" formControlName="dueDate" />
        </mat-form-field>
      </form>
    </mat-dialog-content>
    <mat-dialog-actions align="end">
      <button mat-button color="warn" (click)="deleteTask()">Delete</button>
      <button mat-button (click)="cancel()">Cancel</button>
      <button mat-raised-button color="primary" (click)="save()" [disabled]="form.invalid">Save</button>
    </mat-dialog-actions>
  `,
  styles: [
    `
      .dialog-form {
        display: flex;
        flex-direction: column;
        gap: 4px;
        min-width: 360px;
        padding-top: 8px;
      }
    `,
  ],
})
export class TaskDialogComponent {
  protected readonly data = inject<TaskDialogData>(MAT_DIALOG_DATA);
  private readonly dialogRef = inject(MatDialogRef<TaskDialogComponent>);
  private readonly fb = inject(FormBuilder);

  protected readonly columns = TASK_COLUMNS;
  protected readonly priorities: TaskPriority[] = ['LOW', 'MEDIUM', 'HIGH', 'URGENT'];

  protected readonly form = this.fb.nonNullable.group({
    title: [this.data.task.title, [Validators.required, Validators.maxLength(200)]],
    description: [this.data.task.description ?? ''],
    status: [this.data.task.status],
    priority: [this.data.task.priority],
    assigneeId: [this.data.task.assigneeId ?? ''],
    dueDate: [this.data.task.dueDate ?? ''],
  });

  protected save(): void {
    if (this.form.invalid) {
      return;
    }
    const value = this.form.getRawValue();
    this.dialogRef.close({
      action: 'save',
      title: value.title.trim(),
      description: value.description.trim() || null,
      status: value.status,
      priority: value.priority,
      assigneeId: value.assigneeId || null,
      dueDate: value.dueDate || null,
    } satisfies TaskDialogResult);
  }

  protected deleteTask(): void {
    this.dialogRef.close({ action: 'delete' } satisfies TaskDialogResult);
  }

  protected cancel(): void {
    this.dialogRef.close();
  }
}
