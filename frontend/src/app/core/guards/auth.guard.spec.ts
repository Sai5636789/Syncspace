import { TestBed } from '@angular/core/testing';
import { Router } from '@angular/router';
import { describe, expect, it } from 'vitest';
import { authGuard } from './auth.guard';
import { AuthService } from '../services/auth.service';

describe('authGuard', () => {
  function runGuard(isAuthenticated: boolean): unknown {
    TestBed.configureTestingModule({
      providers: [
        { provide: Router, useValue: { parseUrl: (url: string) => url } },
        { provide: AuthService, useValue: { isAuthenticated } },
      ],
    });
    return TestBed.runInInjectionContext(() => authGuard({} as never, {} as never));
  }

  it('allows the route when authenticated', () => {
    expect(runGuard(true)).toBe(true);
  });

  it('redirects to /login when not authenticated', () => {
    expect(runGuard(false)).toBe('/login');
  });
});
