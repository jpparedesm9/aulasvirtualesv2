// @vitest-environment node
import { assertSameOrigin } from './csrf';

const req = (method: string, headers: Record<string, string>) =>
  new Request('https://inst.aulasvirtuales.cloud/bff/auth/login', { method, headers });

describe('assertSameOrigin', () => {
  it('allows GET without checks', () => {
    expect(assertSameOrigin(req('GET', {}))).toBeNull();
  });
  it('allows same-origin fetch', () => {
    expect(assertSameOrigin(req('POST', { 'sec-fetch-site': 'same-origin', host: 'inst.aulasvirtuales.cloud' }))).toBeNull();
  });
  it('rejects cross-site', async () => {
    const res = assertSameOrigin(req('POST', { 'sec-fetch-site': 'cross-site', host: 'inst.aulasvirtuales.cloud' }));
    expect(res?.status).toBe(403);
    expect((await res!.json()).code).toBe('CSRF');
  });
  it('falls back to Origin vs Host when sec-fetch-site is absent', () => {
    expect(assertSameOrigin(req('POST', { origin: 'https://inst.aulasvirtuales.cloud', host: 'inst.aulasvirtuales.cloud' }))).toBeNull();
    expect(assertSameOrigin(req('POST', { origin: 'https://evil.example', host: 'inst.aulasvirtuales.cloud' }))?.status).toBe(403);
    expect(assertSameOrigin(req('POST', { host: 'inst.aulasvirtuales.cloud' }))?.status).toBe(403);
  });
});
