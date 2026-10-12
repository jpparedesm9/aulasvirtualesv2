import { gamificationApi } from './api';
import { myBadgesKey } from './keys';

describe('gamification api', () => {
  afterEach(() => vi.restoreAllMocks());

  it('usesBffRouteAndKey', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ items: [] }));
    await expect(gamificationApi.myBadges()).resolves.toEqual({ items: [] });
    expect(spy.mock.calls[0]![0]).toBe('/bff/tenant/gamification/me/badges');
    expect(myBadgesKey).toEqual(['gamification', 'me', 'badges']);
  });
});
