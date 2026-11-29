import { TestBed } from '@angular/core/testing';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideHttpClient } from '@angular/common/http';
import { describe, expect, it } from 'vitest';
import { DashboardService } from './dashboard.service';
import { DashboardStats } from '../models/dashboard.model';

const STATS: DashboardStats = {
  workspaceId: 'ws-1',
  memberCount: 2,
  onlineCount: 1,
  documentCount: 3,
  activeDocumentCount: 2,
  tasksByStatus: { TODO: 1, IN_PROGRESS: 1, IN_REVIEW: 0, COMPLETED: 2 },
  completedTasks: 2,
  pendingTasks: 2,
  recentActivity: [],
};

describe('DashboardService', () => {
  it('loads the dashboard for a workspace', () => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    const service = TestBed.inject(DashboardService);
    const http = TestBed.inject(HttpTestingController);
    service.getDashboard('ws-1').subscribe((stats) => {
      expect(stats).toEqual(STATS);
    });
    const req = http.expectOne('/api/v1/workspaces/ws-1/dashboard');
    expect(req.request.method).toBe('GET');
    req.flush(STATS);
    http.verify();
  });
});
