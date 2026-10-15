import { MAX_PAGE, pageOf, qs } from './query';

describe('pageOf', () => {
  it('accepts non-negative integers and falls back to the first page otherwise', () => {
    expect(pageOf('3')).toBe(3);
    expect(pageOf(undefined)).toBe(0);
    expect(pageOf('')).toBe(0);
    expect(pageOf('-2')).toBe(0);
    expect(pageOf('1.5')).toBe(0);
    expect(pageOf('abc')).toBe(0);
  });

  it('caps absurd pages so the backend offset cannot overflow', () => {
    expect(pageOf(String(MAX_PAGE))).toBe(MAX_PAGE);
    expect(pageOf('99999999999')).toBe(MAX_PAGE);
    expect(pageOf('1e30')).toBe(MAX_PAGE);
  });
});

describe('qs', () => {
  it('drops empty values', () => {
    expect(qs({ a: '', b: undefined, c: 'x', d: 0 })).toBe('?c=x&d=0');
  });
});
