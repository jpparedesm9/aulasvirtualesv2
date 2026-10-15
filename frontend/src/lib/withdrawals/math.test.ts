import { splitWithdrawal } from './math';

describe('splitWithdrawal', () => {
  it.each([
    [10_000, 10, 1_000, 9_000],
    [1, 10, 0, 1],
    [4, 10, 0, 4],
    [5, 10, 1, 4],
    [15, 10, 2, 13],
    [105, 10, 11, 94],
    [2_000, 0, 0, 2_000],
    [2_000, 100, 2_000, 0],
  ])('%i c al %i %% → comisión %i, neto %i (igual que WithdrawalMath del backend)', (gross, pct, commission, net) => {
    expect(splitWithdrawal(gross, pct)).toEqual({ commissionCents: commission, netCents: net });
  });
});
