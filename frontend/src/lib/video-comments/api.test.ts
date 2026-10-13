import { forumApi } from '@/lib/community/api';
import { videoCommentsApi } from './api';

const lastCall = () => {
  const [url, init] = vi.mocked(globalThis.fetch).mock.calls.at(-1)!;
  return { url: String(url), method: init?.method ?? 'GET', body: init?.body ? JSON.parse(String(init.body)) : undefined };
};

describe('video comments api', () => {
  beforeEach(() => { vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({ spaceId: 's1', durationSeconds: null, writable: true })); });
  afterEach(() => vi.restoreAllMocks());

  it('usesTheBffRouteAndKey', async () => {
    await videoCommentsApi.space('c 1', 'i/1');
    expect(lastCall()).toMatchObject({ url: '/bff/tenant/courses/c%201/forum/video/by-item/i%2F1', method: 'GET' });
  });

  it('createTopicSendsVideoSecond', async () => {
    await forumApi.createTopic('c1', { body: 'Aquí', videoSecond: 222 }, 's1');
    expect(lastCall()).toMatchObject({ url: '/bff/tenant/courses/c1/forum/spaces/s1/topics', method: 'POST', body: { body: 'Aquí', videoSecond: 222 } });
  });

  it('wallCreateTopicUnchanged', async () => {
    await forumApi.createTopic('c1', { category: 'GENERAL', title: 'T', body: 'B' });
    const call = lastCall();
    expect(call.url).toBe('/bff/tenant/courses/c1/forum/topics');
    expect(call.body).toEqual({ category: 'GENERAL', title: 'T', body: 'B' });
    expect('videoSecond' in call.body).toBe(false);
  });
});
