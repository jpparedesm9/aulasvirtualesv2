import { http, HttpResponse } from 'msw';
import { setupServer } from 'msw/node';

export const API = 'http://api.test';

const b64url = (s: string) => btoa(s).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
export const jwtExp = (exp: number) => `${b64url('{"alg":"RS256"}')}.${b64url(JSON.stringify({ exp, sub: 'u1' }))}.sig`;
const problem = (status: number, code: string, detail = '') =>
  HttpResponse.json({ type: 'about:blank', title: code, status, code, detail }, { status, headers: { 'content-type': 'application/problem+json' } });

/** Última petición vista por los handlers de auth (para aserciones sobre lo que llega al backend). */
export const seen: { login?: { url: string; headers: Headers }; refresh?: { url: string; headers: Headers } } = {};

export const handlers = [
  http.post(`${API}/api/auth/login`, async ({ request }) => {
    seen.login = { url: request.url, headers: request.headers };
    const body = (await request.json()) as { login: string; password: string };
    if (body.password !== 'ok') return problem(401, 'INVALID_CREDENTIALS', 'Usuario o contraseña incorrectos.');
    const platform = request.headers.get('x-forwarded-host') === 'aulasvirtuales.cloud';
    return HttpResponse.json({ accessToken: jwtExp(Math.floor(Date.now() / 1000) + 900), refreshToken: platform ? null : 'rt-1', tokenType: 'Bearer', expiresIn: 900 });
  }),
  http.post(`${API}/api/auth/refresh`, async ({ request }) => {
    seen.refresh = { url: request.url, headers: request.headers };
    const body = (await request.json()) as { refreshToken: string };
    if (body.refreshToken === 'rt-503') return problem(503, 'UNAVAILABLE');
    if (body.refreshToken === 'rt-net') return HttpResponse.error();
    if (body.refreshToken !== 'rt-1') return problem(401, 'TOKEN_INVALID');
    return HttpResponse.json({ accessToken: jwtExp(Math.floor(Date.now() / 1000) + 900), refreshToken: 'rt-2', tokenType: 'Bearer', expiresIn: 900 });
  }),
  http.post(`${API}/api/auth/logout`, () => new HttpResponse(null, { status: 204 })),
  http.get(`${API}/api/tenant/users`, ({ request }) => {
    if (!request.headers.get('authorization')) return problem(401, 'UNAUTHORIZED');
    return HttpResponse.json({ content: [], totalElements: 0, page: 0, size: 50 }, { headers: { etag: '"u1"' } });
  }),
  http.get(`${API}/api/tenant/users/:id`, ({ request, params }) => HttpResponse.json({ id: params.id, url: new URL(request.url).pathname + new URL(request.url).search })),
  http.get(`${API}/api/tenant/cookies`, () => new HttpResponse('{}', { status: 200, headers: { 'content-type': 'application/json', 'set-cookie': 'evil=1; Path=/', 'x-internal': 'secret', etag: '"c1"' } })),
  http.get(`${API}/api/tenant/not-modified`, () => new HttpResponse(null, { status: 304, headers: { etag: '"c1"', 'set-cookie': 'evil=1' } })),
  http.get(`${API}/api/tenant/down`, () => HttpResponse.error()),
  http.post(`${API}/api/tenant/users`, ({ request }) => {
    if (!request.headers.get('authorization')) return problem(401, 'UNAUTHORIZED');
    return HttpResponse.json({ id: 'u2' }, { status: 201 });
  }),
  http.get(`${API}/api/public/tenant`, ({ request }) => HttpResponse.json({
    slug: 'inst', host: request.headers.get('x-forwarded-host'), ip: request.headers.get('x-forwarded-for'), token: request.headers.get('x-proxy-token'),
  })),
];

export const server = setupServer(...handlers);
