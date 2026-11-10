import { DATA_SAVER_POLL_FACTOR, pollInterval } from './poll';

describe('pollInterval', () => {
  it('multiplica por 5 con el modo activo', () => {
    expect(DATA_SAVER_POLL_FACTOR).toBe(5);
    expect(pollInterval(60_000, true)).toBe(300_000);
    expect(pollInterval(60_000, false)).toBe(60_000);
  });
});
