import { platformWithdrawalsApi } from './api';

describe('platformWithdrawalsApi', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json([]));
  });
  const lastUrl = () => String(vi.mocked(globalThis.fetch).mock.calls.at(-1)![0]);

  it('never asks the backend for more than 100 rows and defaults to 50', async () => {
    await platformWithdrawalsApi.list({ size: 500 });
    expect(lastUrl()).toContain('size=100');
    await platformWithdrawalsApi.list();
    expect(lastUrl()).toContain('size=50');
    await platformWithdrawalsApi.payments({ size: 1_000 });
    expect(lastUrl()).toContain('size=100');
    await platformWithdrawalsApi.payments({ size: 20, page: 2 });
    expect(lastUrl()).toContain('size=20');
  });

  it('pages the ledger entries (the balance always comes whole) and caps the page size at 100', async () => {
    await platformWithdrawalsApi.ledger('t-1');
    expect(lastUrl()).toBe('/bff/platform/ledger/t-1');
    await platformWithdrawalsApi.ledger('t-1', 3);
    expect(lastUrl()).toBe('/bff/platform/ledger/t-1?page=3');
    await platformWithdrawalsApi.ledger('t-1', 0, 5_000);
    expect(lastUrl()).toBe('/bff/platform/ledger/t-1?size=100');
  });
});
