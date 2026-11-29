import { TestBed } from '@angular/core/testing';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideHttpClient } from '@angular/common/http';
import { describe, expect, it } from 'vitest';
import { NotificationService } from './notification.service';
import { AppNotification } from '../models/notification.model';

const NOTIFICATION: AppNotification = {
  id: 'n-1',
  userId: 'u-1',
  workspaceId: 'ws-1',
  type: 'TASK_ASSIGNED',
  title: 'Task assigned to you',
  body: 'Ana assigned you "Ship it"',
  resourceId: 't-1',
  readAt: null,
  createdAt: '2026-11-29T00:00:00Z',
};

describe('NotificationService', () => {
  function setup(): { service: NotificationService; http: HttpTestingController } {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    return { service: TestBed.inject(NotificationService), http: TestBed.inject(HttpTestingController) };
  }

  it('lists notifications and the unread count', () => {
    const { service, http } = setup();
    service.listNotifications().subscribe((items) => {
      expect(items).toEqual([NOTIFICATION]);
    });
    const listReq = http.expectOne('/api/v1/notifications');
    expect(listReq.request.method).toBe('GET');
    listReq.flush([NOTIFICATION]);

    service.unreadCount().subscribe((count) => {
      expect(count.unreadCount).toBe(1);
    });
    const countReq = http.expectOne('/api/v1/notifications/unread-count');
    expect(countReq.request.method).toBe('GET');
    countReq.flush({ unreadCount: 1 });
    http.verify();
  });

  it('marks one read and all read', () => {
    const { service, http } = setup();
    service.markRead('n-1').subscribe((item) => {
      expect(item.readAt).not.toBeNull();
    });
    const readReq = http.expectOne('/api/v1/notifications/n-1/read');
    expect(readReq.request.method).toBe('POST');
    readReq.flush({ ...NOTIFICATION, readAt: '2026-11-29T01:00:00Z' });

    service.markAllRead().subscribe((result) => {
      expect(result.markedRead).toBe(1);
    });
    const allReq = http.expectOne('/api/v1/notifications/read-all');
    expect(allReq.request.method).toBe('POST');
    allReq.flush({ markedRead: 1 });
    http.verify();
  });
});
