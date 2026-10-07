import { hasRetryMark, markRetry, stripRetryMark } from './retry-mark';

describe('retry mark', () => {
  it('adds r=1 preserving path and query', () => {
    expect(markRetry('/')).toBe('/?r=1');
    expect(markRetry('/admin/users?page=2')).toBe('/admin/users?page=2&r=1');
    expect(markRetry('/design?preview=1#x')).toBe('/design?preview=1&r=1#x');
  });
  it('detects and strips it', () => {
    expect(hasRetryMark('/a?x=1&r=1')).toBe(true);
    expect(hasRetryMark('/a?r=2')).toBe(false);
    expect(hasRetryMark('/a')).toBe(false);
    expect(stripRetryMark('/a?x=1&r=1')).toBe('/a?x=1');
    expect(stripRetryMark('/?r=1')).toBe('/');
  });
});
