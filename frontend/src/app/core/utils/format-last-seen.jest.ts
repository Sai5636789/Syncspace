/**
 * Jest tests for pure frontend utilities (no Angular TestBed).
 * Component/service specs run under Vitest (`npm test`); this suite runs
 * with `npm run test:jest` and only picks up `*.jest.ts` files.
 */
import { formatLastSeen } from './format-last-seen';

describe('formatLastSeen', () => {
  const now = new Date('2026-12-22T12:00:00Z');
  const ago = (seconds: number) => new Date(now.getTime() - seconds * 1000).toISOString();

  it('handles never-seen and invalid timestamps', () => {
    expect(formatLastSeen(null, now)).toBe('Never seen online');
    expect(formatLastSeen('not-a-date', now)).toBe('Last seen unknown');
  });

  it('formats seconds, minutes and hours', () => {
    expect(formatLastSeen(ago(30), now)).toBe('Last seen just now');
    expect(formatLastSeen(ago(5 * 60), now)).toBe('Last seen 5 min ago');
    expect(formatLastSeen(ago(3 * 3600), now)).toBe('Last seen 3 h ago');
  });

  it('falls back to a date after a day and clamps future times', () => {
    expect(formatLastSeen(ago(48 * 3600), now)).toMatch(/^Last seen \d/);
    expect(formatLastSeen(ago(-120), now)).toBe('Last seen just now');
  });
});
