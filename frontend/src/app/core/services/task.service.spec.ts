import { TestBed } from '@angular/core/testing';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideHttpClient } from '@angular/common/http';
import { describe, expect, it } from 'vitest';
import { TaskService } from './task.service';
import { Task } from '../models/task.model';

const TASK: Task = {
  id: 't-1',
  workspaceId: 'ws-1',
  title: 'Ship it',
  description: null,
  status: 'TODO',
  priority: 'MEDIUM',
  assigneeId: null,
  assigneeDisplayName: null,
  createdById: 'u-1',
  dueDate: null,
  position: 1024,
  version: 0,
  createdAt: '2026-11-29T00:00:00Z',
  updatedAt: '2026-11-29T00:00:00Z',
};

describe('TaskService', () => {
  function setup(): { service: TaskService; http: HttpTestingController } {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    return { service: TestBed.inject(TaskService), http: TestBed.inject(HttpTestingController) };
  }

  it('lists tasks for a workspace', () => {
    const { service, http } = setup();
    service.listTasks('ws-1').subscribe((tasks) => {
      expect(tasks).toEqual([TASK]);
    });
    const req = http.expectOne('/api/v1/workspaces/ws-1/tasks');
    expect(req.request.method).toBe('GET');
    req.flush([TASK]);
    http.verify();
  });

  it('creates a task', () => {
    const { service, http } = setup();
    service.createTask('ws-1', { title: 'Ship it', priority: 'HIGH' }).subscribe((task) => {
      expect(task.title).toBe('Ship it');
    });
    const req = http.expectOne('/api/v1/workspaces/ws-1/tasks');
    expect(req.request.method).toBe('POST');
    expect(req.request.body).toEqual({ title: 'Ship it', priority: 'HIGH' });
    req.flush(TASK);
    http.verify();
  });

  it('updates a task with its version and deletes it', () => {
    const { service, http } = setup();
    service.updateTask('t-1', { version: 0, status: 'IN_PROGRESS', position: 2048 }).subscribe((task) => {
      expect(task.status).toBe('IN_PROGRESS');
    });
    const updateReq = http.expectOne('/api/v1/tasks/t-1');
    expect(updateReq.request.method).toBe('PUT');
    expect(updateReq.request.body).toEqual({ version: 0, status: 'IN_PROGRESS', position: 2048 });
    updateReq.flush({ ...TASK, status: 'IN_PROGRESS', position: 2048, version: 1 });

    service.deleteTask('t-1').subscribe(() => undefined);
    const deleteReq = http.expectOne('/api/v1/tasks/t-1');
    expect(deleteReq.request.method).toBe('DELETE');
    deleteReq.flush(null);
    http.verify();
  });
});
