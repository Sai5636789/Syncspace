import { ComponentFixture, TestBed } from '@angular/core/testing';
import { MatDialog } from '@angular/material/dialog';
import { NoopAnimationsModule } from '@angular/platform-browser/animations';
import { ActivatedRoute } from '@angular/router';
import { Subject, of, throwError } from 'rxjs';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { KanbanComponent, positionForDrop } from './kanban.component';
import { ChatStompService } from '../../core/services/chat-stomp.service';
import { TaskService } from '../../core/services/task.service';
import { WorkspaceService } from '../../core/services/workspace.service';
import { WsEnvelope } from '../../core/models/chat.model';
import { Task } from '../../core/models/task.model';

function task(partial: Partial<Task> & { id: string }): Task {
  return {
    workspaceId: 'ws-1',
    title: 'Task',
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
    ...partial,
  };
}

describe('positionForDrop', () => {
  it('midpoints between neighbours, steps past the end, halves before the first', () => {
    const a = task({ id: 'a', position: 1024 });
    const b = task({ id: 'b', position: 2048 });
    expect(positionForDrop([a, b], 1)).toBe(1536);
    expect(positionForDrop([a, b], 2)).toBe(3072);
    expect(positionForDrop([a, b], 0)).toBe(512);
    expect(positionForDrop([], 0)).toBe(1024);
  });
});

describe('KanbanComponent', () => {
  let fixture: ComponentFixture<KanbanComponent>;
  let component: KanbanComponent;
  let tasksApi: { listTasks: ReturnType<typeof vi.fn>; createTask: ReturnType<typeof vi.fn>; updateTask: ReturnType<typeof vi.fn>; deleteTask: ReturnType<typeof vi.fn> };
  let taskEvents$: Subject<WsEnvelope>;
  let reconnected$: Subject<void>;

  const initialTasks = [
    task({ id: 't-1', title: 'First', position: 1024 }),
    task({ id: 't-2', title: 'Second', position: 2048 }),
    task({ id: 't-3', title: 'Doing', status: 'IN_PROGRESS', position: 1024 }),
  ];

  beforeEach(() => {
    taskEvents$ = new Subject<WsEnvelope>();
    reconnected$ = new Subject<void>();
    tasksApi = {
      listTasks: vi.fn(() => of(initialTasks)),
      createTask: vi.fn((_: string, req: { title: string }) =>
        of(task({ id: 't-new', title: req.title, position: 3072 })),
      ),
      updateTask: vi.fn((id: string, req: { version: number }) =>
        of({ ...initialTasks.find((t) => t.id === id)!, ...req, version: req.version + 1 }),
      ),
      deleteTask: vi.fn(() => of(undefined)),
    };
    TestBed.configureTestingModule({
      imports: [KanbanComponent, NoopAnimationsModule],
      providers: [
        { provide: TaskService, useValue: tasksApi },
        { provide: WorkspaceService, useValue: { listMembers: () => of([]) } },
        {
          provide: ChatStompService,
          useValue: { connect: vi.fn(), disconnect: vi.fn(), taskEvents$, reconnected$ },
        },
        { provide: MatDialog, useValue: { open: vi.fn(() => ({ afterClosed: () => of(undefined) })) } },
        {
          provide: ActivatedRoute,
          useValue: { snapshot: { paramMap: { get: () => 'ws-1' } } },
        },
      ],
    });
    fixture = TestBed.createComponent(KanbanComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  });

  it('groups loaded tasks into columns sorted by position', () => {
    expect(component['tasksFor']('TODO').map((t) => t.id)).toEqual(['t-1', 't-2']);
    expect(component['tasksFor']('IN_PROGRESS').map((t) => t.id)).toEqual(['t-3']);
    expect(component['tasksFor']('COMPLETED')).toEqual([]);
  });

  it('applies TASK_CREATED and TASK_UPDATED events live', () => {
    const created: WsEnvelope = {
      eventId: 'e-1', eventType: 'TASK_CREATED', workspaceId: 'ws-1', resourceId: 't-4',
      actorId: 'u-2', timestamp: '2026-11-29T00:00:00Z', version: 0,
      payload: { task: task({ id: 't-4', title: 'Live one', position: 3072 }) },
    };
    taskEvents$.next(created);
    expect(component['tasksFor']('TODO').map((t) => t.id)).toEqual(['t-1', 't-2', 't-4']);

    const updated: WsEnvelope = {
      eventId: 'e-2', eventType: 'TASK_UPDATED', workspaceId: 'ws-1', resourceId: 't-1',
      actorId: 'u-2', timestamp: '2026-11-29T00:00:00Z', version: 1,
      payload: { task: task({ id: 't-1', title: 'Renamed', position: 1024, version: 1 }) },
    };
    taskEvents$.next(updated);
    expect(component['tasksFor']('TODO')[0].title).toBe('Renamed');
  });

  it('drops a task into another column with a midpoint position and PUTs the move', () => {
    const dragged = initialTasks[1];
    component['drop'](
      { item: { data: dragged }, currentIndex: 0 } as never,
      'IN_PROGRESS',
    );
    expect(tasksApi.updateTask).toHaveBeenCalledWith(
      't-2',
      expect.objectContaining({ version: 0, status: 'IN_PROGRESS', position: 512 }),
    );
    expect(component['tasksFor']('IN_PROGRESS').map((t) => t.id)).toEqual(['t-2', 't-3']);
  });

  it('on a 409 it reloads the board and shows a notice', () => {
    tasksApi.updateTask.mockReturnValueOnce(
      throwError(() => ({ status: 409 })),
    );
    const dragged = initialTasks[0];
    component['drop'](
      { item: { data: dragged }, currentIndex: 0 } as never,
      'IN_PROGRESS',
    );
    expect(tasksApi.listTasks).toHaveBeenCalledTimes(2);
    expect(component['notice']()).toContain('changed by someone else');
  });

  it('creates a task from the form', () => {
    component['createForm'].setValue({ title: 'New one', priority: 'HIGH', assigneeId: '', dueDate: '' });
    component['createTask']();
    expect(tasksApi.createTask).toHaveBeenCalledWith(
      'ws-1',
      { title: 'New one', priority: 'HIGH', assigneeId: null, dueDate: null },
    );
    expect(component['tasksFor']('TODO').some((t) => t.id === 't-new')).toBe(true);
  });

  it('reloads tasks after a reconnect', () => {
    reconnected$.next();
    expect(tasksApi.listTasks).toHaveBeenCalledTimes(2);
  });
});
