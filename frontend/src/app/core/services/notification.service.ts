import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { environment } from '../../../environments/environment';
import { AppNotification } from '../models/notification.model';

/** The signed-in user's notification API calls. */
@Injectable({ providedIn: 'root' })
export class NotificationService {
  private readonly http = inject(HttpClient);
  private readonly apiUrl = `${environment.apiUrl}/notifications`;

  listNotifications(unreadOnly = false): Observable<AppNotification[]> {
    return this.http.get<AppNotification[]>(this.apiUrl, {
      params: unreadOnly ? { unreadOnly: 'true' } : {},
    });
  }

  unreadCount(): Observable<{ unreadCount: number }> {
    return this.http.get<{ unreadCount: number }>(`${this.apiUrl}/unread-count`);
  }

  markRead(notificationId: string): Observable<AppNotification> {
    return this.http.post<AppNotification>(`${this.apiUrl}/${notificationId}/read`, {});
  }

  markAllRead(): Observable<{ markedRead: number }> {
    return this.http.post<{ markedRead: number }>(`${this.apiUrl}/read-all`, {});
  }
}
