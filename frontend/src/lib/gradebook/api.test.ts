import { exportCsvUrl, gradebookApi } from './api';

const calls: Array<{ url: string; method: string; body: unknown; type: string | null }> = [];
beforeEach(() => {
  calls.length = 0;
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const body = init?.body;
    calls.push({ url: String(input), method: String(init?.method ?? 'GET'), body: typeof body === 'string' ? JSON.parse(body) : body, type: new Headers(init?.headers).get('content-type') });
    return Response.json({ ok: true });
  });
});
afterEach(() => vi.restoreAllMocks());

describe('gradebookApi', () => {
  it('la cuadrícula lleva paralelo, búsqueda y página', async () => {
    await gradebookApi.grid('c 1', { group: 'g1', q: 'ana maría', page: 2 });
    expect(calls[0]!.url).toBe('/bff/tenant/courses/c%201/gradebook?group=g1&q=ana+mar%C3%ADa&page=2');
    await gradebookApi.grid('c1', { group: null, q: '', page: 0 });
    expect(calls[1]!.url).toBe('/bff/tenant/courses/c1/gradebook');
  });

  it('escribe celdas con su versión', async () => {
    await gradebookApi.grade('c1', { itemId: 'i1', userId: 'u1', points: 8.5, version: 3 });
    expect(calls[0]).toMatchObject({ url: '/bff/tenant/courses/c1/gradebook/cells', method: 'PUT', body: { itemId: 'i1', userId: 'u1', points: 8.5, version: 3 } });
    await gradebookApi.exempt('c1', { activityItemId: 'a1', userId: 'u1', exempt: true, reason: 'Viaje', version: 0 });
    expect(calls[1]).toMatchObject({ url: '/bff/tenant/courses/c1/gradebook/cells/exempt', method: 'PUT', body: { activityItemId: 'a1', userId: 'u1', exempt: true, reason: 'Viaje', version: 0 } });
    await gradebookApi.history('c1', 'r1', 'u1');
    expect(calls[2]!.url).toBe('/bff/tenant/courses/c1/gradebook/cells/history?ref=r1&userId=u1');
  });

  it('publicar, cerrar y reabrir un bloque o el curso', async () => {
    await gradebookApi.publish('c1', 'i1', true);
    expect(calls[0]).toMatchObject({ url: '/bff/tenant/courses/c1/gradebook/structure/items/i1/publication', method: 'PUT', body: { published: true } });
    await gradebookApi.closePreview('c1', 'b1');
    expect(calls[1]!.url).toBe('/bff/tenant/courses/c1/gradebook/blocks/b1/close-preview');
    await gradebookApi.close('c1', 'b1', 4);
    expect(calls[2]).toMatchObject({ url: '/bff/tenant/courses/c1/gradebook/blocks/b1/close', method: 'POST', body: { version: 4 } });
    await gradebookApi.reopen('c1', null, 'Corrección', 5);
    expect(calls[3]).toMatchObject({ url: '/bff/tenant/courses/c1/gradebook/reopen', method: 'POST', body: { reason: 'Corrección', version: 5 } });
    await gradebookApi.closePreview('c1', null);
    expect(calls[4]!.url).toBe('/bff/tenant/courses/c1/gradebook/close-preview');
  });

  it('importa el archivo tal cual como text/csv', async () => {
    const file = new File(['usuario;Examen\nana;8,5\n'], 'notas.csv', { type: 'application/vnd.ms-excel' });
    await gradebookApi.importPreview('c1', file);
    expect(calls[0]).toMatchObject({ url: '/bff/tenant/courses/c1/gradebook/import/preview', method: 'POST', type: 'text/csv' });
    expect(calls[0]!.body).toBe(file);
    await gradebookApi.importApply('c1', file);
    expect(calls[1]).toMatchObject({ url: '/bff/tenant/courses/c1/gradebook/import', method: 'POST', type: 'text/csv' });
  });
});

describe('exportCsvUrl', () => {
  it('lleva la vista y el paralelo', () => {
    expect(exportCsvUrl('c1', 'official', null)).toBe('/bff/tenant/courses/c1/gradebook/export.csv?view=official');
    expect(exportCsvUrl('c1', 'full', 'g1')).toBe('/bff/tenant/courses/c1/gradebook/export.csv?view=full&group=g1');
  });
});
