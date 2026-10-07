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
    expect(csp).toContain("connect-src 'self' https://s3.aulasvirtuales.cloud");
    expect(csp).toContain("font-src 'self'");
    expect(csp).not.toContain('https://other.example');
    expect(buildCsp('abc123', { imgOrigins: [], connectOrigins: [] })).not.toContain('https://s3.aulasvirtuales.cloud');
  });
  it('locks framing and base', () => {
    expect(csp).toContain("frame-ancestors 'none'");
    expect(csp).toContain("base-uri 'self'");
    expect(csp).toContain("object-src 'none'");
    expect(csp).toContain("frame-src 'self'");
  });
  it("allows self framing only when asked (theme preview)", () => {
    const origins = { imgOrigins: [], connectOrigins: [] };
    expect(buildCsp('n', origins, { selfFraming: true })).toContain("frame-ancestors 'self';");
    expect(buildCsp('n', origins, { selfFraming: true })).not.toContain("frame-ancestors 'none'");
  });
  it('ignores empty origins', () => {
    expect(buildCsp('n', { imgOrigins: [''], connectOrigins: [] })).toContain("img-src 'self' data:;");
  });
  it("adds 'unsafe-eval' to script-src only in dev", () => {
    const origins = { imgOrigins: [], connectOrigins: [] };
    expect(buildCsp('n', origins, { dev: true })).toContain("script-src 'self' 'nonce-n' 'strict-dynamic' 'unsafe-eval';");
    expect(buildCsp('n', origins)).not.toContain('unsafe-eval');
    expect(buildCsp('n', origins, { dev: false })).not.toContain('unsafe-eval');
  });
});
