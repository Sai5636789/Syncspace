import { ComponentFixture, TestBed } from '@angular/core/testing';
import { NoopAnimationsModule } from '@angular/platform-browser/animations';
import { Subject, of } from 'rxjs';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { NotificationBellComponent } from './notification-bell.component';
import { ChatStompService } from '../../services/chat-stomp.service';
import { NotificationService } from '../../services/notification.service';
import { AppNotification } from '../../models/notification.model';
import { WsEnvelope } from '../../models/chat.model';

function notification(partial: Partial<AppNotification> & { id: string }): AppNotification {
  return {
    userId: 'u-1',
    workspaceId: 'ws-1',
    type: 'TASK_ASSIGNED',
    title: 'Task assigned to you',
    body: 'Ana assigned you "Ship it"',
    resourceId: 't-1',
    readAt: null,
    createdAt: '2026-11-29T00:00:00Z',
    ...partial,
  };
}

describe('NotificationBellComponent', () => {
  let fixture: ComponentFixture<NotificationBellComponent>;
  let component: NotificationBellComponent;
  let notificationsApi: {
    listNotifications: ReturnType<typeof vi.fn>;
    markRead: ReturnType<typeof vi.fn>;
    markAllRead: ReturnType<typeof vi.fn>;
  };
  let notificationEvents$: Subject<WsEnvelope>;

  beforeEach(() => {
    notificationEvents$ = new Subject<WsEnvelope>();
    notificationsApi = {
      listNotifications: vi.fn(() => of([
        notification({ id: 'n-1' }),
        notification({ id: 'n-2', readAt: '2026-11-29T01:00:00Z' }),
      ])),
      markRead: vi.fn((id: string) =>
        of(notification({ id, readAt: '2026-11-29T02:00:00Z' })),
      ),
      markAllRead: vi.fn(() => of({ markedRead: 1 })),
    };
    TestBed.configureTestingModule({
      imports: [NotificationBellComponent, NoopAnimationsModule],
      providers: [
        { provide: NotificationService, useValue: notificationsApi },
        { provide: ChatStompService, useValue: { notificationEvents$ } },
      ],
    });
    fixture = TestBed.createComponent(NotificationBellComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  });

  it('loads notifications and counts the unread ones', () => {
    expect(component['notifications']()).toHaveLength(2);
    expect(component['unreadCount']()).toBe(1);
  });

  it('prepends a live NOTIFICATION_CREATED event and bumps the count', () => {
    notificationEvents$.next({
      eventId: 'e-1',
      eventType: 'NOTIFICATION_CREATED',
      workspaceId: 'ws-1',
      resourceId: 'n-3',
      actorId: 'u-2',
      timestamp: '2026-11-29T00:00:00Z',
      version: 1,
      payload: { notification: notification({ id: 'n-3', title: 'You were mentioned' }) },
    });
    expect(component['notifications']()[0].id).toBe('n-3');
    expect(component['unreadCount']()).toBe(2);
  });

  it('marks one notification read', () => {
    const first = component['notifications']()[0];
    component['markRead'](first);
    expect(notificationsApi.markRead).toHaveBeenCalledWith('n-1');
    expect(component['unreadCount']()).toBe(0);
    expect(component['notifications']()[0].readAt).not.toBeNull();
  });

  it('marks all read', () => {
    component['markAllRead'](new Event('click'));
    expect(notificationsApi.markAllRead).toHaveBeenCalled();
    expect(component['unreadCount']()).toBe(0);
    expect(component['notifications']().every((item) => item.readAt !== null)).toBe(true);
  });
});
