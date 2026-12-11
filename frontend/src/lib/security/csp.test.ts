import { buildCsp, PAYBOX_FRAME_ORIGINS, PAYBOX_INLINE_HANDLER_HASHES } from './csp';

describe('buildCsp', () => {
  const csp = buildCsp('abc123', { imgOrigins: ['https://s3.aulasvirtuales.cloud'], connectOrigins: ['https://s3.aulasvirtuales.cloud'] });
  it('uses the nonce for scripts and styles', () => {
    expect(csp).toContain("script-src 'self' 'nonce-abc123' 'strict-dynamic'");
    expect(csp).toContain("style-src 'self' 'nonce-abc123'");
  });
  it('allows inline style attributes but not inline style elements', () => {
    expect(csp).toContain("style-src-attr 'unsafe-inline'");
    expect(csp).toContain("style-src 'self' 'nonce-abc123';");
  });
  it('only allows self plus the tenant S3 origins for img/connect, and self for fonts', () => {
    expect(csp).toContain("img-src 'self' data: https://s3.aulasvirtuales.cloud");
    expect(csp).toContain("connect-src 'self' https://s3.aulasvirtuales.cloud;");
    expect(csp).toContain("font-src 'self'");
    expect(csp).not.toContain('https://other.example');
    expect(buildCsp('abc123', { imgOrigins: [], connectOrigins: [] })).not.toContain('https://s3.aulasvirtuales.cloud');
  });
  it('locks framing and base', () => {
    expect(csp).toContain("frame-ancestors 'none'");
    expect(csp).toContain("base-uri 'self'");
    expect(csp).toContain("object-src 'none'");
    expect(csp).toContain("frame-src 'self' https://www.youtube-nocookie.com;");
  });
  it("allows self framing only when asked (theme preview)", () => {
    const origins = { imgOrigins: [], connectOrigins: [] };
    expect(buildCsp('n', origins, { selfFraming: true })).toContain("frame-ancestors 'self';");
    expect(buildCsp('n', origins, { selfFraming: true })).not.toContain("frame-ancestors 'none'");
  });
  it('allows blob: frames only when asked (certificate template preview)', () => {
    const origins = { imgOrigins: [], connectOrigins: [] };
    expect(buildCsp('n', origins, { blobFrames: true })).toContain("frame-src 'self' blob: https://www.youtube-nocookie.com;");
    expect(buildCsp('n', origins, { blobFrames: true })).toContain("object-src 'none'");
    expect(buildCsp('n', origins)).not.toContain('blob:');
    expect(buildCsp('n', origins, { blobFrames: false })).not.toContain('blob:');
  });
  it('ignores empty origins', () => {
    expect(buildCsp('n', { imgOrigins: [''], connectOrigins: [] })).toContain("img-src 'self' data: https://i.ytimg.com;");
  });
  it('allows YouTube (nocookie) players, their thumbnails and S3 documents in frames', () => {
    const c = buildCsp('n', { imgOrigins: [], connectOrigins: [], frameOrigins: ['https://s3.aulasvirtuales.cloud'] });
    expect(c).toContain("frame-src 'self' https://s3.aulasvirtuales.cloud https://www.youtube-nocookie.com;");
    expect(c).toContain("img-src 'self' data: https://i.ytimg.com;");
    expect(c).toContain("media-src 'self' https://s3.aulasvirtuales.cloud;"); // material audio served from S3
    expect(c).not.toContain('https://www.youtube.com');
    expect(c).not.toMatch(/(^|[ ;])\*/); // no wildcard origins
    expect(buildCsp('n', { imgOrigins: [], connectOrigins: [] })).toContain("frame-src 'self' https://www.youtube-nocookie.com;");
  });
  it('adds poster origins to img-src only', () => {
    const c = buildCsp('n', { imgOrigins: [], connectOrigins: [], mediaImgOrigins: ['https://posters.example.test'] });
    expect(c).toContain("img-src 'self' data: https://i.ytimg.com https://posters.example.test;");
    expect(c.match(/posters\.example\.test/g)).toHaveLength(1);
  });
  it('csp includes VIDEO_SERVICE_ORIGINS in frame-src and connect-src but not media-src', () => {
    const vs = ['https://video.example.test', 'https://acct.r2.example.test'];
    const c = buildCsp('n', { imgOrigins: [], connectOrigins: vs, frameOnlyOrigins: vs });
    expect(c).toContain("frame-src 'self' https://video.example.test https://acct.r2.example.test https://www.youtube-nocookie.com;");
    expect(c).toContain("connect-src 'self' https://video.example.test https://acct.r2.example.test;");
    expect(c).toContain("media-src 'self';");
    expect(c).not.toMatch(/img-src[^;]*video\.example\.test/);
  });
  it("adds 'unsafe-eval' to script-src only in dev", () => {
    const origins = { imgOrigins: [], connectOrigins: [] };
    expect(buildCsp('n', origins, { dev: true })).toContain("script-src 'self' 'nonce-n' 'strict-dynamic' 'unsafe-eval';");
    expect(buildCsp('n', origins)).not.toContain('unsafe-eval');
    expect(buildCsp('n', origins, { dev: false })).not.toContain('unsafe-eval');
  });
  it('adds realtime origins to connect, media and worker', () => {
    const c = buildCsp('n', { imgOrigins: [], connectOrigins: ['https://s3.example'], realtimeOrigins: ['https://*.realtime.example', 'wss://*.realtime.example', 'https://sfu.example'] });
    expect(c).toContain("connect-src 'self' https://s3.example https://*.realtime.example wss://*.realtime.example https://sfu.example wss://sfu.example;");
    expect(c).toContain("media-src 'self' blob:;");
    expect(c).toContain("worker-src 'self' blob:;");
  });
  it('realtime origins never change script-src', () => {
    const base = buildCsp('n', { imgOrigins: [], connectOrigins: [] });
    const withRealtime = buildCsp('n', { imgOrigins: [], connectOrigins: [], realtimeOrigins: ['https://nexora.example'] });
    const script = (p: string) => p.split(';').find((d) => d.trim().startsWith('script-src ')) ?? '';
    expect(script(withRealtime)).toBe(script(base));
    expect(script(withRealtime)).toContain("'strict-dynamic'");
  });
  it('blobMedia adds blob: to media-src only (the upload dialog probes the local video with an objectURL)', () => {
    const c = buildCsp('n', { imgOrigins: [], connectOrigins: [], frameOrigins: ['https://s3.example'] }, { blobMedia: true });
    expect(c).toContain("media-src 'self' https://s3.example blob:;");
    expect(c).not.toMatch(/(frame-src|worker-src|img-src|connect-src)[^;]*blob:/);
    // also with the meeting: only once
    const both = buildCsp('n', { imgOrigins: [], connectOrigins: [], realtimeOrigins: ['https://sfu.example'] }, { blobMedia: true });
    expect(both).toContain("media-src 'self' blob:;");
  });
  describe('payment origins (/pagar)', () => {
    const directive = (policy: string, name: string) => policy.split(';').map((d) => d.trim()).find((d) => d.startsWith(`${name} `)) ?? '';
    const PAY = ['https://paybox.example', 'https://code.example'];

    it('paymentOriginsExtendAllRelevantDirectives', () => {
      const c = buildCsp('n', { imgOrigins: ['https://s3.example'], connectOrigins: ['https://s3.example'], paymentOrigins: PAY });
      for (const name of ['script-src', 'style-src', 'font-src', 'img-src', 'connect-src', 'frame-src', 'form-action']) {
        for (const o of PAY) expect(directive(c, name)).toContain(o);
      }
      // the nonce and 'strict-dynamic' remain; no 'unsafe-eval' or 'unsafe-inline' in scripts
      expect(directive(c, 'script-src')).toBe("script-src 'self' 'nonce-n' 'strict-dynamic' https://paybox.example https://code.example");
      expect(c).not.toContain('unsafe-eval');
      expect(directive(c, 'style-src')).toBe("style-src 'self' 'nonce-n' https://paybox.example https://code.example");
      expect(directive(c, 'form-action')).toBe("form-action 'self' https://paybox.example https://code.example");
      // the other directives do not change
      for (const name of ['default-src', 'media-src', 'frame-ancestors', 'base-uri', 'object-src', 'style-src-attr']) {
        for (const o of PAY) expect(directive(c, name)).not.toContain(o);
      }
      expect(c).toContain("frame-ancestors 'none'");
    });

    it('paymentPageAllowsOnlyTheHashedCloseHandlerOfThePaybox', async () => {
      const c = buildCsp('n', { imgOrigins: [], connectOrigins: [], paymentOrigins: PAY });
      // `<button onclick="Data.closeModal()">`: the hash is that of the exact attribute text, with 'unsafe-hashes'; never 'unsafe-inline'
      // Web Crypto, like production code: the `node:*` modules stay banned in src/ (they do not exist on the Workers runtime), tests included.
      const digest = new Uint8Array(await crypto.subtle.digest('SHA-256', new TextEncoder().encode('Data.closeModal()')));
      const hash = `'sha256-${btoa(String.fromCharCode(...digest))}'`;
      expect(PAYBOX_INLINE_HANDLER_HASHES).toEqual([hash]);
      expect(directive(c, 'script-src-attr')).toBe(`script-src-attr 'unsafe-hashes' ${hash}`);
      expect(directive(c, 'script-src')).not.toContain('unsafe-inline');
      expect(directive(c, 'script-src-attr')).not.toContain('unsafe-inline');
    });

    it('paymentPageAllowsTheCardinal3dsFrameOnlyInFrameSrc', () => {
      const c = buildCsp('n', { imgOrigins: ['https://s3.example'], connectOrigins: ['https://s3.example'], paymentOrigins: PAY });
      // the Paybox iframe navigates itself to the Cardinal challenge: the parent's frame-src validates it
      expect(directive(c, 'frame-src')).toContain('https://*.cardinalcommerce.com');
      expect(PAYBOX_FRAME_ORIGINS).toEqual(['https://*.cardinalcommerce.com']);
      for (const name of ['default-src', 'script-src', 'style-src', 'img-src', 'font-src', 'connect-src', 'media-src', 'form-action', 'script-src-attr']) {
        expect(directive(c, name)).not.toContain('cardinalcommerce');
      }
      // without the payment page, no policy carries it
      const base = { imgOrigins: ['https://s3.example'], connectOrigins: ['https://s3.example'] };
      for (const opts of [{}, { dev: true }, { blobMedia: true, blobFrames: true }, { selfFraming: true }]) {
        expect(buildCsp('n', { ...base, paymentOrigins: [] }, opts)).not.toContain('cardinalcommerce');
        expect(buildCsp('n', base, opts)).not.toContain('cardinalcommerce');
      }
    });

    it('onlyThePaymentPageGetsScriptSrcAttr', () => {
      const base = { imgOrigins: ['https://s3.example'], connectOrigins: ['https://s3.example'] };
      for (const opts of [{}, { dev: true }, { blobMedia: true, blobFrames: true }, { selfFraming: true }]) {
        expect(buildCsp('n', { ...base, paymentOrigins: [] }, opts)).not.toContain('script-src-attr');
        expect(buildCsp('n', base, opts)).not.toContain('script-src-attr');
      }
    });

    it('drops empty and duplicate payment origins', () => {
      const c = buildCsp('n', { imgOrigins: [], connectOrigins: [], paymentOrigins: ['', '  ', 'https://a.example', 'https://a.example'] });
      expect(directive(c, 'frame-src').match(/https:\/\/a\.example/g)).toHaveLength(1);
    });

    it('noPaymentOriginsMeansUnchangedPolicy', () => {
      const base = { imgOrigins: ['https://s3.example'], connectOrigins: ['https://s3.example'], frameOrigins: ['https://s3.example'] };
      for (const opts of [{}, { dev: true }, { blobMedia: true, blobFrames: true }]) {
        expect(buildCsp('n', { ...base, paymentOrigins: [] }, opts)).toBe(buildCsp('n', base, opts));
        expect(buildCsp('n', { ...base, paymentOrigins: ['', ' '] }, opts)).toBe(buildCsp('n', base, opts));
      }
      // today's policy, literally
      expect(buildCsp('n', { imgOrigins: [], connectOrigins: [], paymentOrigins: [] })).toBe(
        "default-src 'self'; script-src 'self' 'nonce-n' 'strict-dynamic'; style-src 'self' 'nonce-n'; style-src-attr 'unsafe-inline'; "
        + "img-src 'self' data: https://i.ytimg.com; font-src 'self'; connect-src 'self'; "
        + "frame-src 'self' https://www.youtube-nocookie.com; media-src 'self'; frame-ancestors 'none'; "
        + "base-uri 'self'; form-action 'self'; object-src 'none';",
      );
    });
  });

  it('other routes keep the policy without worker-src, blob media or realtime hosts', () => {
    const c = buildCsp('n', { imgOrigins: [], connectOrigins: ['https://s3.example'] });
    expect(c).not.toContain('worker-src');
    expect(c).toContain("media-src 'self';");
    expect(c).not.toContain('blob:');
    expect(c).not.toContain('wss:');
    // an empty list is the same as not passing it
    expect(buildCsp('n', { imgOrigins: [], connectOrigins: [], realtimeOrigins: [] })).not.toContain('worker-src');
  });
});
