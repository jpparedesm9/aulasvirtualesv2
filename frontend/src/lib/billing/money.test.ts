import { formatUsd, monthlyEquivalent } from './money';

describe('money', () => {
  it('formats cents as USD in the given locale', () => {
    expect(formatUsd(2000, 'en')).toBe('$20.00');
    expect(formatUsd(20400, 'es').replace(/\s/g, ' ')).toMatch(/204,00/);
    expect(formatUsd(0, 'en')).toBe('$0.00');
  });
  it('computes the monthly equivalent of an annual price', () => {
    expect(monthlyEquivalent(20400)).toBe(1700);
  });
});
