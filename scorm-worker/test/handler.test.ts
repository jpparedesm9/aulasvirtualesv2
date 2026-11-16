import { describe, expect, it } from 'vitest';
import { handle } from '../src/handler';
import { ACME, ANA, EXP, HOST, LUIS, OTRA, PKG, PLAYER_HTML, PREFIX, TENANT, env, fileUrl, get, playerUrl, token } from './fakes';

const HTML = '<!doctype html><p>hola</p>';

function withPackage() {
  const e = env();
  e.bucket.put(PREFIX + 'm1/index.html', HTML);
  e.bucket.put(PREFIX + 'js/app.js', 'console.log(1)');
  e.bucket.put(PREFIX + 'video/clase.mp4', new Uint8Array(Array.from({ length: 100 }, (_, i) => i)));
  return e;
}

/** Espera las escrituras de caché en segundo plano. */
const settle = (e: ReturnType<typeof env>) => Promise.all(e.pending);

describe('handle — /p/<token>/<ruta>', () => {
  it('servesAFileOfThePackageWithMimeAndNosniff', async () => {
    const e = withPackage();
    const r = await handle(get(await fileUrl('m1/index.html')), e);
    expect(r.status).toBe(200);
    expect(await r.text()).toBe(HTML);
    expect(r.headers.get('content-type')).toBe('text/html');   // sin charset: decide el <meta> del paquete
    expect(r.headers.get('x-content-type-options')).toBe('nosniff');
    expect(r.headers.get('referrer-policy')).toBe('no-referrer');
    expect(r.headers.get('cache-control')).toBe('private, max-age=3600');
    expect(r.headers.get('content-security-policy')).toBe(`frame-ancestors 'self' ${ACME}`);
    const js = await handle(get(await fileUrl('js/app.js')), e);
    expect(js.headers.get('content-type')).toBe('text/javascript');
    expect(e.bucket.gets.map((g) => g.key)).toEqual([PREFIX + 'm1/index.html', PREFIX + 'js/app.js']);

    const head = await handle(get(await fileUrl('m1/index.html'), {}, 'HEAD'), withPackage());
    expect(head.status).toBe(200);
    expect(head.headers.get('content-type')).toBe('text/html');
    expect(await head.text()).toBe('');

    expect((await handle(get(await fileUrl('m1/nada.html')), e)).status).toBe(404);
  });

  it('badSignatureExpiredOtherPackageOrOtherPersonIs403', async () => {
    const e = withPackage();
    const good = await token();
    const parts = good.split('.');
    const swap = (i: number, v: string) => parts.map((p, j) => (j === i ? v : p)).join('.');
    const forged = [
      await token({ key: 'otra-clave' }),
      swap(2, '00000000-0000-0000-0000-000000000009'),   // otro paquete con la firma de este
      swap(3, LUIS),                                     // otra persona con la firma de Ana
      swap(6, 'f'.repeat(64)),
    ];
    for (const t of forged) expect((await handle(get(`${HOST}/p/${t}/m1/index.html`), e)).status, t).toBe(403);
    const expired = env({ now: () => EXP });
    expired.bucket = e.bucket;
    expect((await handle(get(await fileUrl('m1/index.html')), expired)).status).toBe(403);
    expect((await handle(get(await playerUrl()), expired)).status).toBe(403);
    expect(e.bucket.gets).toHaveLength(0);

    // Un token válido de otro paquete no abre los archivos de este: la clave sale del paquete firmado.
    const other = await handle(get(await fileUrl('m1/index.html', { pkg: '00000000-0000-0000-0000-000000000009' })), e);
    expect(other.status).toBe(404);
    expect(e.bucket.gets.map((g) => g.key)).toEqual([`t/${TENANT}/scorm/00000000-0000-0000-0000-000000000009/m1/index.html`]);
  });

  it('malformedTokenIs400', async () => {
    const e = withPackage();
    const good = await token();
    for (const t of [good.toUpperCase(), good.replace('v1.', 'v2.'), 'v1.abc', `${good}%20`, `${good.slice(0, -1)}!`]) {
      expect((await handle(get(`${HOST}/p/${t}/m1/index.html`), e)).status, t).toBe(400);
      expect((await handle(get(`${HOST}/player/${t}`), e)).status, t).toBe(400);
    }
    expect(e.bucket.gets).toHaveLength(0);
  });

  it('pathOutsideThePackageIs404', async () => {
    const e = withPackage();
    const t = await token();
    for (const path of ['', 'm1/', 'm1//index.html', 'm1%2Findex.html', 'm1%5Cindex.html', '..%2Fx', 'a%zz.html', 'a%00.html', 'a%C3.html']) {
      expect((await handle(get(`${HOST}/p/${t}/${path}`), e)).status, path).toBe(404);
    }
    expect((await handle(get(`${HOST}/p/${t}`), e)).status).toBe(404);      // sin ruta: no se listan carpetas
    expect(e.bucket.gets).toHaveLength(0);
  });

  it('cacheKeyHasNoToken', async () => {
    const e = withPackage();
    const first = await handle(get(await fileUrl('m1/index.html', { user: ANA, origin: ACME })), e);
    expect(await first.text()).toBe(HTML);
    await settle(e);
    expect(e.cache.keys()).toEqual([`${HOST}/_s/${TENANT}/${PKG}/m1/index.html`]);
    const stored = e.cache.entries.get(e.cache.keys()[0]!)!;
    expect(stored.headers['cache-control']).toBe('public, max-age=2592000, immutable');

    const second = await handle(get(await fileUrl('m1/index.html', { user: LUIS, origin: OTRA })), e);
    expect(second.status).toBe(200);
    expect(await second.text()).toBe(HTML);
    expect(second.headers.get('content-type')).toBe('text/html');
    expect(second.headers.get('cache-control')).toBe('private, max-age=3600');
    expect(e.cache.hits).toBe(1);
    expect(e.bucket.gets).toHaveLength(1);
    // Otra escritura de la misma ruta (%6D = m) es la misma entrada.
    await handle(get(await fileUrl('%6D1/index.html')), e);
    expect(e.cache.hits).toBe(2);
  });

  it('frameAncestorsComesFromTheSignedOrigin', async () => {
    const e = withPackage();
    const a = await handle(get(await fileUrl('m1/index.html', { user: ANA, origin: ACME })), e);
    await a.text();
    await settle(e);
    const stored = e.cache.entries.get(e.cache.keys()[0]!)!;
    expect(stored.headers['content-security-policy']).toBeUndefined();       // la caché no guarda el origen de nadie

    const b = await handle(get(await fileUrl('m1/index.html', { user: LUIS, origin: OTRA })), e);
    expect(e.cache.hits).toBe(1);
    expect(b.headers.get('content-security-policy')).toBe(`frame-ancestors 'self' ${OTRA}`);

    const player = await handle(get(await playerUrl({ origin: OTRA })), e);
    expect(player.status).toBe(200);
    expect(player.headers.get('content-security-policy')).toBe(`frame-ancestors ${OTRA}`);
    expect(player.headers.get('content-type')).toBe('text/html; charset=utf-8');
    expect(player.headers.get('cache-control')).toBe('no-store');
    expect(player.headers.get('x-content-type-options')).toBe('nosniff');
    expect(player.headers.get('referrer-policy')).toBe('no-referrer');
    expect(await player.text()).toBe(PLAYER_HTML);
    expect((await handle(get(`${await playerUrl()}/x`), e)).status).toBe(404);
  });

  it('rangeIsServedFromTheBucket', async () => {
    const e = withPackage();
    const r = await handle(get(await fileUrl('video/clase.mp4'), { range: 'bytes=10-19' }), e);
    expect(r.status).toBe(206);
    expect(r.headers.get('content-range')).toBe('bytes 10-19/100');
    expect(r.headers.get('content-length')).toBe('10');
    expect(r.headers.get('content-type')).toBe('video/mp4');
    expect(r.headers.get('content-security-policy')).toBe(`frame-ancestors 'self' ${ACME}`);
    expect([...new Uint8Array(await r.arrayBuffer())]).toEqual([10, 11, 12, 13, 14, 15, 16, 17, 18, 19]);
    expect(e.bucket.gets.at(-1)).toEqual({ key: PREFIX + 'video/clase.mp4', range: { offset: 10, length: 10 } });

    const tail = await handle(get(await fileUrl('video/clase.mp4'), { range: 'bytes=-5' }), e);
    expect(tail.headers.get('content-range')).toBe('bytes 95-99/100');
    const bad = await handle(get(await fileUrl('video/clase.mp4'), { range: 'bytes=100-' }), e);
    expect(bad.status).toBe(416);
    expect(bad.headers.get('content-range')).toBe('bytes */100');
    await settle(e);
    expect(e.cache.keys()).toHaveLength(0);
    expect(e.cache.hits).toBe(0);
  });

  it('neverSetsCookies', async () => {
    const e = withPackage();
    const responses = [
      await handle(get(await fileUrl('m1/index.html')), e),
      await handle(get(await fileUrl('m1/index.html')), e),
      await handle(get(await fileUrl('video/clase.mp4'), { range: 'bytes=0-1' }), e),
      await handle(get(await playerUrl()), e),
      await handle(get(await fileUrl('nada')), e),
      await handle(get(`${HOST}/otra`), e),
    ];
    await settle(e);
    for (const r of responses) expect(r.headers.get('set-cookie')).toBeNull();
    for (const k of e.cache.keys()) expect(e.cache.entries.get(k)!.headers['set-cookie']).toBeUndefined();
  });

  it('503WithoutSecret', async () => {
    for (const signingKey of ['', '   ']) {
      const r = await handle(get(await playerUrl()), env({ signingKey }));
      expect(r.status, JSON.stringify(signingKey)).toBe(503);
      expect(r.headers.get('cache-control')).toBe('no-store');
    }
  });

  it('headFromTheCacheHasNoBodyAndReleasesTheCachedOne', async () => {
    const e = withPackage();
    await (await handle(get(await fileUrl('m1/index.html')), e)).text();
    await settle(e);
    let cancelled = false;
    const match = e.cache.match.bind(e.cache);
    e.cache.match = async (u) => {
      const hit = await match(u);
      if (!hit) return hit;
      const body = new ReadableStream({ start: (c) => c.enqueue(new TextEncoder().encode('x')), cancel: () => { cancelled = true; } });
      return new Response(body, { headers: hit.headers });
    };
    const head = await handle(get(await fileUrl('m1/index.html'), {}, 'HEAD'), e);
    expect(head.status).toBe(200);
    expect(head.headers.get('content-security-policy')).toBe(`frame-ancestors 'self' ${ACME}`);
    expect(await head.text()).toBe('');
    expect(cancelled).toBe(true);
  });

  it('405OnPost', async () => {
    const e = withPackage();
    expect((await handle(get(await fileUrl('m1/index.html'), {}, 'POST'), e)).status).toBe(405);
    const post = await handle(get(await playerUrl(), {}, 'POST'), e);
    expect(post.status).toBe(405);
    expect(post.headers.get('allow')).toBe('GET, HEAD');
    expect((await handle(get(`${HOST}/otra`), e)).status).toBe(404);
  });

  it('headOnThePlayerHasTheHeadersWithoutTheBody', async () => {
    const e = withPackage();
    const head = await handle(get(await playerUrl({ origin: OTRA }), {}, 'HEAD'), e);
    expect(head.status).toBe(200);
    expect(head.headers.get('content-security-policy')).toBe(`frame-ancestors ${OTRA}`);
    expect(head.headers.get('content-type')).toBe('text/html; charset=utf-8');
    expect(head.headers.get('cache-control')).toBe('no-store');
    expect(await head.text()).toBe('');
    expect((await handle(get(`${await playerUrl()}/x`, {}, 'HEAD'), e)).status).toBe(404);
    expect((await handle(get(await playerUrl(), {}, 'HEAD'), env({ now: () => EXP }))).status).toBe(403);
  });

  it('aBucketFailureIs502AndIsNotCached', async () => {
    const e = withPackage();
    e.bucket.failing = true;
    const r = await handle(get(await fileUrl('m1/index.html')), e);
    expect(r.status).toBe(502);
    expect(r.headers.get('cache-control')).toBe('no-store');
    await settle(e);
    expect(e.cache.keys()).toHaveLength(0);
  });
});
