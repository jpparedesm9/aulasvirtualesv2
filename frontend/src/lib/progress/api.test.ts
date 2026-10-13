import { __resetRefreshForTests } from '@/lib/auth/client';
import { markComplete, sendBeat, unmarkComplete } from './api';

const unauthorized = () => new Response(JSON.stringify({ status: 401, code: 'TOKEN_INVALID' }), { status: 401, headers: { 'content-type': 'application/problem+json' } });

describe('progress api — sesión caducada', () => {
  beforeEach(() => {
    __resetRefreshForTests();
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
    // Refresh fallido + 401 en todo: un fetch normal terminaría en /login.
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => (String(input).endsWith('/bff/auth/refresh') ? new Response(null, { status: 401 }) : unauthorized()));
  });

  it.each([
    ['sendBeat', () => sendBeat('c1', 'i1', { deltaSeconds: 5, position: 5 })],
    ['markComplete', () => markComplete('c1', 'i1')],
    ['unmarkComplete', () => unmarkComplete('c1', 'i1')],
  ])('%s con un 401 irrecuperable no lleva al login', async (_name, call) => {
    const assign = vi.fn();
    vi.stubGlobal('location', { pathname: '/tenant/courses/c1', search: '', assign });
    await expect(call()).rejects.toMatchObject({ code: 'TOKEN_INVALID' });
    expect(assign).not.toHaveBeenCalled();
  });
});
