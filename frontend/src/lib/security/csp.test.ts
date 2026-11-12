import { buildCsp } from './csp';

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
    expect(csp).toContain("connect-src 'self' https://s3.aulasvirtuales.cloud https://video.bunnycdn.com;");
    expect(csp).toContain("font-src 'self'");
    expect(csp).not.toContain('https://other.example');
    expect(buildCsp('abc123', { imgOrigins: [], connectOrigins: [] })).not.toContain('https://s3.aulasvirtuales.cloud');
  });
  it('locks framing and base', () => {
    expect(csp).toContain("frame-ancestors 'none'");
    expect(csp).toContain("base-uri 'self'");
    expect(csp).toContain("object-src 'none'");
    expect(csp).toContain("frame-src 'self' https://www.youtube-nocookie.com https://player.mediadelivery.net;");
  });
  it("allows self framing only when asked (theme preview)", () => {
    const origins = { imgOrigins: [], connectOrigins: [] };
    expect(buildCsp('n', origins, { selfFraming: true })).toContain("frame-ancestors 'self';");
    expect(buildCsp('n', origins, { selfFraming: true })).not.toContain("frame-ancestors 'none'");
  });
  it('allows blob: frames only when asked (certificate template preview)', () => {
    const origins = { imgOrigins: [], connectOrigins: [] };
    expect(buildCsp('n', origins, { blobFrames: true })).toContain("frame-src 'self' blob: https://www.youtube-nocookie.com https://player.mediadelivery.net;");
    expect(buildCsp('n', origins, { blobFrames: true })).toContain("object-src 'none'");
    expect(buildCsp('n', origins)).not.toContain('blob:');
    expect(buildCsp('n', origins, { blobFrames: false })).not.toContain('blob:');
  });
  it('ignores empty origins', () => {
    expect(buildCsp('n', { imgOrigins: [''], connectOrigins: [] })).toContain("img-src 'self' data: https://i.ytimg.com;");
  });
  it('allows YouTube (nocookie) players, their thumbnails and S3 documents in frames', () => {
    const c = buildCsp('n', { imgOrigins: [], connectOrigins: [], frameOrigins: ['https://s3.aulasvirtuales.cloud'] });
    expect(c).toContain("frame-src 'self' https://s3.aulasvirtuales.cloud https://www.youtube-nocookie.com https://player.mediadelivery.net;");
    expect(c).toContain("img-src 'self' data: https://i.ytimg.com;");
    expect(c).toContain("media-src 'self' https://s3.aulasvirtuales.cloud;"); // audio del material servido desde S3
    expect(c).not.toContain('https://www.youtube.com');
    expect(c).not.toMatch(/(^|[ ;])\*/); // sin orígenes comodín
    expect(buildCsp('n', { imgOrigins: [], connectOrigins: [] })).toContain("frame-src 'self' https://www.youtube-nocookie.com https://player.mediadelivery.net;");
  });
  it('allows the Bunny player, direct TUS uploads and the Bunny CDN thumbnails only', () => {
    const c = buildCsp('n', { imgOrigins: [], connectOrigins: [], mediaImgOrigins: ['https://vz-test.b-cdn.net'] });
    expect(c).toContain("connect-src 'self' https://video.bunnycdn.com;");
    expect(c).toContain("img-src 'self' data: https://i.ytimg.com https://vz-test.b-cdn.net;");
    expect(c).toContain('https://player.mediadelivery.net');
    expect(buildCsp('n', { imgOrigins: [], connectOrigins: [] })).not.toContain('b-cdn.net');
    expect(c).not.toContain('https://iframe.mediadelivery.net');
  });
  it('csp includes VIDEO_SERVICE_ORIGINS in frame-src and connect-src but not media-src', () => {
    const vs = ['https://video.example.test', 'https://acct.r2.example.test'];
    const c = buildCsp('n', { imgOrigins: [], connectOrigins: vs, frameOnlyOrigins: vs });
    expect(c).toContain("frame-src 'self' https://video.example.test https://acct.r2.example.test https://www.youtube-nocookie.com https://player.mediadelivery.net;");
    expect(c).toContain("connect-src 'self' https://video.example.test https://acct.r2.example.test https://video.bunnycdn.com;");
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
    expect(c).toContain("connect-src 'self' https://s3.example https://video.bunnycdn.com https://*.realtime.example wss://*.realtime.example https://sfu.example wss://sfu.example;");
    expect(c).toContain("media-src 'self' blob:;");
    expect(c).toContain("worker-src 'self' blob:;");
  });
  it('blobMedia adds blob: to media-src only (the upload dialog probes the local video with an objectURL)', () => {
    const c = buildCsp('n', { imgOrigins: [], connectOrigins: [], frameOrigins: ['https://s3.example'] }, { blobMedia: true });
    expect(c).toContain("media-src 'self' https://s3.example blob:;");
    expect(c).not.toMatch(/(frame-src|worker-src|img-src|connect-src)[^;]*blob:/);
    // con la reunión también: una sola vez
    const both = buildCsp('n', { imgOrigins: [], connectOrigins: [], realtimeOrigins: ['https://sfu.example'] }, { blobMedia: true });
    expect(both).toContain("media-src 'self' blob:;");
  });
  it('other routes keep the policy without worker-src, blob media or realtime hosts', () => {
    const c = buildCsp('n', { imgOrigins: [], connectOrigins: ['https://s3.example'] });
    expect(c).not.toContain('worker-src');
    expect(c).toContain("media-src 'self';");
    expect(c).not.toContain('blob:');
    expect(c).not.toContain('wss:');
    // una lista vacía equivale a no pasarla
    expect(buildCsp('n', { imgOrigins: [], connectOrigins: [], realtimeOrigins: [] })).not.toContain('worker-src');
  });
});
