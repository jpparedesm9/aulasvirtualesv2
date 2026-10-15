import { centsToInput, parseUsdToCents } from './money';

describe('membership money', () => {
  it('parses dollars with dot or comma into cents', () => {
    expect(parseUsdToCents('15')).toBe(1500);
    expect(parseUsdToCents('15.5')).toBe(1550);
    expect(parseUsdToCents('15,05')).toBe(1505);
    expect(parseUsdToCents(' 0 ')).toBe(0);
    expect(parseUsdToCents('1000')).toBe(100000);
  });
  it('rejects anything else', () => {
    for (const bad of ['', 'abc', '-1', '1000.01', '15.555', '1e3']) expect(parseUsdToCents(bad), bad).toBeNull();
  });
  it('formats cents for the input', () => {
    expect(centsToInput(1500)).toBe('15.00');
    expect(centsToInput(5)).toBe('0.05');
  });
});
