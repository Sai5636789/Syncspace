import { Component, OnDestroy, OnInit, inject, signal } from '@angular/core';
import { MatBadgeModule } from '@angular/material/badge';
import { MatButtonModule } from '@angular/material/button';
import { MatIconModule } from '@angular/material/icon';
import { MatMenuModule } from '@angular/material/menu';
import { Subscription } from 'rxjs';
import { AppNotification, NotificationCreatedPayload } from '../../models/notification.model';
import { WsEnvelope } from '../../models/chat.model';
import { ChatStompService } from '../../services/chat-stomp.service';
import { NotificationService } from '../../services/notification.service';

/**
 * Notification bell in the app toolbar: unread badge, menu with the
 * latest notifications, mark-read / mark-all-read.
 *
 * Live updates arrive on the user's STOMP queue — which only flows
 * while a workspace view holds a connection — so the list is also
 * re-read from REST every time the menu opens. The badge is always
 * the persisted unread count, never a guess.
 */
@Component({
  selector: 'app-notification-bell',
  imports: [MatBadgeModule, MatButtonModule, MatIconModule, MatMenuModule],
  template: `
    <button
      mat-icon-button
      [matMenuTriggerFor]="menu"
      (menuOpened)="refresh()"
      aria-label="Notifications"
    >
      <mat-icon [matBadge]="unreadCount() || null" matBadgeColor="warn" matBadgeSize="small">
        notifications
      </mat-icon>
    </button>
    <mat-menu #menu="matMenu" class="notification-menu">
      <div class="menu-header">
        <span>Notifications</span>
        <button mat-button (click)="markAllRead($event)" [disabled]="unreadCount() === 0">
          Mark all read
        </button>
      </div>
      @if (notifications().length === 0) {
        <p class="empty">No notifications yet.</p>
      } @else {
        @for (notification of notifications(); track notification.id) {
          <button
            mat-menu-item
            [class.unread]="notification.readAt === null"
            (click)="markRead(notification)"
          >
            <span class="notification-title">{{ notification.title }}</span>
            @if (notification.body) {
              <span class="notification-body">{{ notification.body }}</span>
            }
          </button>
        }
      }
    </mat-menu>
  `,
  styles: [
    `
      .menu-header {
        display: flex;
        justify-content: space-between;
        align-items: center;
        padding: 4px 8px 4px 16px;
        font-weight: 600;
      }
      .empty {
        padding: 8px 16px;
        margin: 0;
        color: #5f6368;
      }
      .unread {
        font-weight: 600;
      }
      .notification-title {
        display: block;
      }
      .notification-body {
        display: block;
        font-size: 12px;
        font-weight: normal;
        color: #5f6368;
        white-space: normal;
      }
    `,
  ],
})
export class NotificationBellComponent implements OnInit, OnDestroy {
  private readonly notificationsApi = inject(NotificationService);
  private readonly stomp = inject(ChatStompService);

  protected readonly notifications = signal<AppNotification[]>([]);
  protected readonly unreadCount = signal(0);

  private subscriptions = new Subscription();

  ngOnInit(): void {
    this.refresh();
    this.subscriptions.add(
      this.stomp.notificationEvents$.subscribe((envelope) => this.handleEvent(envelope)),
    );
  }

  ngOnDestroy(): void {
    this.subscriptions.unsubscribe();
  }

  protected refresh(): void {
    this.notificationsApi.listNotifications().subscribe({
      next: (items) => {
        this.notifications.set(items);
        this.unreadCount.set(items.filter((item) => item.readAt === null).length);
      },
      error: () => undefined,
    });
  }

  protected markRead(notification: AppNotification): void {
    if (notification.readAt !== null) {
      return;
    }
    this.notificationsApi.markRead(notification.id).subscribe({
      next: (saved) => {
        this.notifications.update((items) =>
          items.map((item) => (item.id === saved.id ? saved : item)),
        );
        this.unreadCount.update((count) => Math.max(0, count - 1));
      },
      error: () => undefined,
    });
  }

  protected markAllRead(event: Event): void {
    // Keep the menu open while marking all read.
    event.stopPropagation();
    this.notificationsApi.markAllRead().subscribe({
      next: () => {
        this.notifications.update((items) =>
          items.map((item) =>
            item.readAt === null ? { ...item, readAt: new Date().toISOString() } : item,
          ),
        );
        this.unreadCount.set(0);
      },
      error: () => undefined,
    });
  }

  private handleEvent(envelope: WsEnvelope): void {
    if (envelope.eventType !== 'NOTIFICATION_CREATED') {
      return;
    }
    const payload = envelope.payload as NotificationCreatedPayload;
    const notification = payload?.notification;
    if (!notification) {
      return;
    }
    this.notifications.update((items) =>
      items.some((item) => item.id === notification.id)
        ? items
        : [notification, ...items].slice(0, 50),
    );
    if (notification.readAt === null) {
      this.unreadCount.update((count) => count + 1);
    }
  }
}
