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
});
