import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { environment } from '../../../environments/environment';
import { CreateTaskRequest, Task, UpdateTaskRequest } from '../models/task.model';

/** Task API calls. Membership and roles are enforced server-side. */
@Injectable({ providedIn: 'root' })
export class TaskService {
  private readonly http = inject(HttpClient);

  listTasks(workspaceId: string): Observable<Task[]> {
    return this.http.get<Task[]>(`${environment.apiUrl}/workspaces/${workspaceId}/tasks`);
  }

  createTask(workspaceId: string, request: CreateTaskRequest): Observable<Task> {
    return this.http.post<Task>(`${environment.apiUrl}/workspaces/${workspaceId}/tasks`, request);
  }

  updateTask(taskId: string, request: UpdateTaskRequest): Observable<Task> {
    return this.http.put<Task>(`${environment.apiUrl}/tasks/${taskId}`, request);
  }

  deleteTask(taskId: string): Observable<void> {
    return this.http.delete<void>(`${environment.apiUrl}/tasks/${taskId}`);
  }
}
