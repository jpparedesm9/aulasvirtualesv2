import { hasBounceMark, hasRetryMark, markBounce, markRetry, stripBounceMark, stripMarks, stripRetryMark } from './retry-mark';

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

describe('bounce mark', () => {
  it('adds b=1 preserving path and query', () => {
    expect(markBounce('/')).toBe('/?b=1');
    expect(markBounce('/admin/users?page=2')).toBe('/admin/users?page=2&b=1');
  });
  it('detects and strips it without touching r', () => {
    expect(hasBounceMark('/a?x=1&b=1')).toBe(true);
    expect(hasBounceMark('/a?b=0')).toBe(false);
    expect(hasBounceMark('/a?r=1')).toBe(false);
    expect(stripBounceMark('/a?b=1&r=1')).toBe('/a?r=1');
  });
  it('stripMarks removes both marks and keeps the rest', () => {
    expect(stripMarks('/a?x=1&r=1&b=1#h')).toBe('/a?x=1#h');
    expect(stripMarks('/a')).toBe('/a');
  });
});
