import { formatSecond, parseSecond } from './time';

describe('formatSecond', () => {
  it.each([[0, '0:00'], [5, '0:05'], [222, '3:42'], [3600, '1:00:00'], [3725, '1:02:05'], [86399, '23:59:59'], [-4, '0:00'], [Number.NaN, '0:00']])('%s -> %s', (s, out) => {
    expect(formatSecond(s)).toBe(out);
  });
});

describe('parseSecond', () => {
  it('accepts plain decimal integers within range', () => {
    expect(parseSecond('222')).toBe(222);
    expect(parseSecond('0')).toBe(0);
    expect(parseSecond('86399')).toBe(86399);
    expect(parseSecond('007')).toBe(7);
  });
  it.each([null, '', '-1', 'abc', '1.5', '86400', '+5', ' 5', '5 ', '0x10', '1e3', '１２', '9999999999999999999'])('rejects %j', (raw) => {
    expect(parseSecond(raw)).toBeNull();
  });
});
