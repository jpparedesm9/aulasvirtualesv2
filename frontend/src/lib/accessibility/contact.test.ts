import { getAccessibilityContact } from './contact';

vi.mock('server-only', () => ({}));
const mocks = vi.hoisted(() => ({ fetchBackend: vi.fn() }));
vi.mock('@/lib/tenant/server', () => ({ fetchBackend: mocks.fetchBackend }));

const answer = (status: number, body: unknown) => new Response(JSON.stringify(body), { status, headers: { 'content-type': 'application/json' } });

describe('getAccessibilityContact', () => {
  beforeEach(() => { mocks.fetchBackend.mockReset(); });

  it('devuelve el correo recortado de una respuesta 200', async () => {
    mocks.fetchBackend.mockResolvedValue(answer(200, { contactEmail: ' a@b.test ' }));
    expect(await getAccessibilityContact('inst.localhost')).toBe('a@b.test');
  });
  it('pide sin caché y con un plazo de 2 s para que un backend lento no deje colgado el acceso', async () => {
    mocks.fetchBackend.mockResolvedValue(answer(200, { contactEmail: null }));
    await getAccessibilityContact('inst.localhost');
    const init = mocks.fetchBackend.mock.calls[0]![1] as { cache: string; signal: AbortSignal };
    expect(init.cache).toBe('no-store');
    expect(init.signal).toBeInstanceOf(AbortSignal);
    expect(init.signal.aborted).toBe(false);
  });
  it('un plazo vencido o una red caída cuentan como «sin contacto»', async () => {
    mocks.fetchBackend.mockImplementation(() => Promise.reject(Object.assign(new Error('The operation timed out.'), { name: 'TimeoutError' })));
    expect(await getAccessibilityContact('inst.localhost')).toBeNull();
  });
  it('una respuesta que no es 200 cuenta como «sin contacto»', async () => {
    mocks.fetchBackend.mockResolvedValue(answer(404, {}));
    expect(await getAccessibilityContact('inst.localhost')).toBeNull();
  });
});
