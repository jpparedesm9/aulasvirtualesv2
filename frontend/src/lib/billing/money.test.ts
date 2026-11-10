import { formatUsd, monthlyEquivalent, parseUsdToCents } from './money';

describe('money', () => {
  it('formats cents as USD in the given locale', () => {
    expect(formatUsd(2000, 'en')).toBe('$20.00');
    expect(formatUsd(20400, 'es').replace(/\s/g, ' ')).toMatch(/204,00/);
    expect(formatUsd(0, 'en')).toBe('$0.00');
  });
  it('computes the monthly equivalent of an annual price', () => {
    expect(monthlyEquivalent(20400)).toBe(1700);
  });
  it('parses a signed USD amount into integer cents without floating-point error', () => {
    expect(parseUsdToCents('-25.00')).toBe(-2500);
    expect(parseUsdToCents('+25,5')).toBe(2550);
    expect(parseUsdToCents(' 0.29 ')).toBe(29);
    expect(parseUsdToCents('1.15')).toBe(115);
    expect(parseUsdToCents('19.99')).toBe(1999);
    expect(parseUsdToCents('7')).toBe(700);
    expect(parseUsdToCents('')).toBeNull();
    expect(parseUsdToCents('abc')).toBeNull();
    expect(parseUsdToCents('1.234')).toBeNull();
    expect(parseUsdToCents('1e3')).toBeNull();
  });
});
