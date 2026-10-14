import { centsToUsd, dateToIso, parseInteger, usdToCents } from './format';

describe('usdToCents', () => {
  it('converts USD with up to two decimals to cents', () => {
    expect(usdToCents('25')).toBe(2500);
    expect(usdToCents('25.5')).toBe(2550);
    expect(usdToCents('25,50')).toBe(2550);
    expect(usdToCents('0')).toBe(0);
    expect(usdToCents('19.99')).toBe(1999);
    expect(usdToCents('1000000')).toBe(100_000_000);
  });
  it('rejects negatives, text, extra decimals and amounts above the limit', () => {
    for (const bad of ['', '-1', 'abc', '1.234', '1000000.01', '1e3', '1,000.00']) expect(usdToCents(bad)).toBeNull();
  });
});

describe('centsToUsd / parseInteger / dateToIso', () => {
  it('formats cents with two decimals', () => { expect(centsToUsd(2500)).toBe('25.00'); expect(centsToUsd(5)).toBe('0.05'); });
  it('parses integers with a minimum', () => {
    expect(parseInteger('5', 1)).toBe(5);
    expect(parseInteger('0', 1)).toBeNull();
    expect(parseInteger('1.5')).toBeNull();
    expect(parseInteger('')).toBeNull();
  });
  it('turns a date into a UTC instant; the end date is exclusive of the next day', () => {
    expect(dateToIso('2026-03-01')).toBe('2026-03-01T00:00:00.000Z');
    expect(dateToIso('2026-03-31', true)).toBe('2026-04-01T00:00:00.000Z');
    expect(dateToIso('')).toBeUndefined();
    expect(dateToIso('nope')).toBeUndefined();
  });
});
