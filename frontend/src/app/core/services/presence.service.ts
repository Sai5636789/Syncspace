import { Injectable, inject } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { Observable } from 'rxjs';
import { environment } from '../../../environments/environment';
import { PresenceMember } from '../models/presence.model';

export { formatLastSeen } from '../utils/format-last-seen';

/** Presence REST reads. The live state arrives over STOMP (ChatStompService); this is the recovery source. */
@Injectable({ providedIn: 'root' })
export class PresenceService {
  private readonly http = inject(HttpClient);
  private readonly apiUrl = `${environment.apiUrl}/workspaces`;

  listPresence(workspaceId: string): Observable<PresenceMember[]> {
    return this.http.get<PresenceMember[]>(`${this.apiUrl}/${workspaceId}/presence`);
  }
}
