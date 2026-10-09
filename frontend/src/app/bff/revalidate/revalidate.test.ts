// @vitest-environment node
import { revalidateTag } from 'next/cache';
import { POST } from './route';

vi.mock('next/cache', () => ({ revalidateTag: vi.fn() }));

const req = (o: { site?: string; cookie?: string; host?: string } = {}) =>
  new Request('https://inst.aulasvirtuales.cloud/bff/revalidate', {
    method: 'POST',
    headers: { 'sec-fetch-site': o.site ?? 'same-origin', ...(o.cookie ? { cookie: o.cookie } : {}), ...(o.host ? { 'x-tenant-host': o.host } : {}) },
  });

describe('POST /bff/revalidate', () => {
  beforeEach(() => vi.mocked(revalidateTag).mockClear());

  it('expires the theme, tenant and site tags of the host and returns 204', () => {
    const res = POST(req({ cookie: 'av_at=abc', host: 'Inst.Aulasvirtuales.Cloud:3000' }));
    expect(res.status).toBe(204);
    expect(revalidateTag).toHaveBeenCalledWith('theme:inst.aulasvirtuales.cloud', { expire: 0 });
    expect(revalidateTag).toHaveBeenCalledWith('tenant:inst.aulasvirtuales.cloud', { expire: 0 });
    expect(revalidateTag).toHaveBeenCalledWith('site:inst.aulasvirtuales.cloud', { expire: 0 });
  });
  it('rejects cross-site requests and requests without a session', () => {
    expect(POST(req({ site: 'cross-site', cookie: 'av_at=abc' })).status).toBe(403);
    expect(POST(req()).status).toBe(401);
    expect(revalidateTag).not.toHaveBeenCalled();
  });
});
