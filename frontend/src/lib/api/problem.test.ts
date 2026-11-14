import { ApiError, isApiError, parseProblem } from './problem';

const res = (status: number, body: unknown, type = 'application/problem+json') => new Response(JSON.stringify(body), { status, headers: { 'content-type': type } });

describe('parseProblem', () => {
  it('maps a backend problem with field errors', async () => {
    const e = await parseProblem(res(422, { status: 422, code: 'VALIDATION', detail: 'Datos inválidos', errors: [{ field: 'slug', message: 'obligatorio' }] }));
    expect(e).toBeInstanceOf(ApiError);
    expect(isApiError(e)).toBe(true);
    expect(e.code).toBe('VALIDATION');
    expect(e.fieldErrors).toEqual({ slug: 'obligatorio' });
    expect(e.message).toBe('Datos inválidos');
  });
  it('maps THEME_INVALID path to a field error', async () => {
    const e = await parseProblem(res(422, { status: 422, code: 'THEME_INVALID', detail: 'La personalización del tema no es válida: color.accent.default: color hex #RRGGBB' }));
    expect(e.fieldErrors).toEqual({ 'color.accent.default': 'color hex #RRGGBB' });
  });
  it('takes the wait of a 429 from Retry-After when the body lacks it (the body wins otherwise)', async () => {
    const hdr = (body: unknown, retry: string) => new Response(JSON.stringify(body), { status: 429, headers: { 'content-type': 'application/problem+json', 'retry-after': retry } });
    expect((await parseProblem(hdr({ status: 429, code: 'RATE_LIMITED' }, '60'))).problem?.retryAfterSeconds).toBe(60);
    expect((await parseProblem(hdr({ status: 429, code: 'RATE_LIMITED', retryAfterSeconds: 12 }, '60'))).problem?.retryAfterSeconds).toBe(12);
    expect((await parseProblem(hdr({ status: 429, code: 'RATE_LIMITED' }, 'Wed, 21 Oct 2015 07:28:00 GMT'))).problem?.retryAfterSeconds).toBeUndefined();
    expect((await parseProblem(res(429, { status: 429, code: 'RATE_LIMITED' }))).problem?.retryAfterSeconds).toBeUndefined();
  });
  it('handles non-json bodies', async () => {
    const e = await parseProblem(new Response('boom', { status: 502, headers: { 'content-type': 'text/plain' } }));
    expect(e.status).toBe(502);
    expect(e.code).toBe('HTTP_502');
  });
  it('falls back to the title and the HTTP status when the problem is sparse', async () => {
    const e = await parseProblem(res(500, { title: 'Boom' }));
    expect(e.status).toBe(500);
    expect(e.code).toBe('HTTP_500');
    expect(e.message).toBe('Boom');
  });
  it('tolerates a malformed json body', async () => {
    const e = await parseProblem(new Response('{not json', { status: 400, headers: { 'content-type': 'application/json' } }));
    expect(e.status).toBe(400);
    expect(e.code).toBe('HTTP_400');
  });
  it('isApiError rejects plain errors', () => {
    expect(isApiError(new Error('x'))).toBe(false);
  });
});
