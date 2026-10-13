import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { renderHook, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import { searchKey } from './hooks';
import { semanticSearchKey, useSemanticSearch } from './semantic';

function setup() {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
  return { qc, wrapper };
}
const page = { items: [], status: 'OK' as const };

describe('useSemanticSearch', () => {
  afterEach(() => vi.restoreAllMocks());

  it('usesTheBffRouteAndKey', async () => {
    const { qc, wrapper } = setup();
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(page));
    const { result } = renderHook(() => useSemanticSearch('c1', 'cómo rendir', undefined, true), { wrapper });
    await waitFor(() => expect(result.current.data).toEqual(page));
    expect(String(spy.mock.calls[0]![0])).toBe('/bff/tenant/courses/c1/forum/search/semantic?q=c%C3%B3mo%20rendir');
    expect(qc.getQueryData(semanticSearchKey('c1', 'cómo rendir'))).toEqual(page);
    expect(semanticSearchKey('c1', 'ab')).toEqual(['forum', 'c1', 'search', 'semantic', 'ab']);
  });

  it('spaceRouteWhenSpaceId', async () => {
    const { wrapper } = setup();
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(page));
    const { result } = renderHook(() => useSemanticSearch('c1', 'ab', 's9', true), { wrapper });
    await waitFor(() => expect(result.current.data).toEqual(page));
    expect(String(spy.mock.calls[0]![0])).toBe('/bff/tenant/courses/c1/forum/spaces/s9/search/semantic?q=ab');
    expect(semanticSearchKey('c1', 'ab', 's9')).not.toEqual(semanticSearchKey('c1', 'ab'));
  });

  it('doesNotCollideWithLexicalKey', () => {
    expect(semanticSearchKey('c1', 'ab')).not.toEqual(searchKey('c1', 'ab'));
    // Ni siquiera una palabra «semantic» en el modo de palabras coincide con la clave del modo por significado.
    expect(semanticSearchKey('c1', 'ab')).not.toEqual(searchKey('c1', 'semantic'));
    expect(semanticSearchKey('c1', 'ab', 's1').slice(0, 4)).toEqual(['forum', 'c1', 'in', 's1']);
  });

  it('disabledDoesNotFetch', async () => {
    const { wrapper } = setup();
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(page));
    renderHook(() => useSemanticSearch('c1', 'ab', undefined, false), { wrapper });
    renderHook(() => useSemanticSearch('c1', 'a', undefined, true), { wrapper });
    await new Promise((r) => setTimeout(r, 30));
    expect(spy).not.toHaveBeenCalled();
  });

  it.each([500, 422])('doesNotRetryOn%i', async (status) => {
    // Cliente con los valores por defecto de la app (reintento global), no el de pruebas sin reintentos.
    const qc = new QueryClient();
    const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => new Response(JSON.stringify({ type: 'about:blank', title: 'x', status, code: 'BOOM' }), { status, headers: { 'content-type': 'application/problem+json' } }));
    const { result } = renderHook(() => useSemanticSearch('c1', 'ab'), { wrapper });
    await waitFor(() => expect(result.current.isError).toBe(true));
    await new Promise((r) => setTimeout(r, 1500));
    expect(spy).toHaveBeenCalledTimes(1);
  });
});
