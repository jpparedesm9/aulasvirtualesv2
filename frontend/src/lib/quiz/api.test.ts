import { bankApi } from './api';

function stub(body: unknown = {}) {
  const calls: Array<{ method: string; url: string; body: unknown }> = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (url, init) => {
    const raw = init?.body;
    calls.push({ method: String(init?.method ?? 'GET'), url: String(url), body: typeof raw === 'string' ? JSON.parse(raw) : raw });
    return new Response(JSON.stringify(body), { status: 200 });
  });
  return calls;
}

const BASE = '/bff/tenant/courses/c%201/question-bank';

describe('bankApi', () => {
  afterEach(() => vi.restoreAllMocks());

  it('categorías: listar, crear, renombrar y borrar', async () => {
    const calls = stub();
    await bankApi.categories('c 1');
    await bankApi.createCategory('c 1', 'Unidad 1');
    await bankApi.renameCategory('c 1', 'k1', 'Unidad 2');
    await bankApi.deleteCategory('c 1', 'k1');
    expect(calls).toEqual([
      { method: 'GET', url: `${BASE}/categories`, body: undefined },
      { method: 'POST', url: `${BASE}/categories`, body: { name: 'Unidad 1' } },
      { method: 'PATCH', url: `${BASE}/categories/k1`, body: { name: 'Unidad 2' } },
      { method: 'DELETE', url: `${BASE}/categories/k1`, body: undefined },
    ]);
  });

  it('lista con filtros y cursor, omitiendo los vacíos', async () => {
    const calls = stub({ items: [], nextCursor: null });
    await bankApi.questions('c 1', { category: 'k1', type: 'ESSAY', q: 'ley de ohm' }, 'cur');
    await bankApi.questions('c 1', { category: null, type: null, q: '' });
    expect(calls[0]!.url).toBe(`${BASE}/questions?category=k1&type=ESSAY&q=ley%20de%20ohm&cursor=cur`);
    expect(calls[1]!.url).toBe(`${BASE}/questions`);
  });

  it('crear, leer, editar (también como nueva) y borrar una pregunta', async () => {
    const calls = stub();
    const input = { type: 'DESCRIPTION' as const, categoryId: null, name: 'N', textMd: 'T', images: [], defaultPoints: 0, generalFeedbackMd: null, data: { type: 'description' as const } };
    await bankApi.createQuestion('c 1', input);
    await bankApi.question('c 1', 'q1');
    await bankApi.updateQuestion('c 1', 'q1', input);
    await bankApi.updateQuestion('c 1', 'q1', input, true);
    await bankApi.deleteQuestion('c 1', 'q1');
    expect(calls.map((c) => `${c.method} ${c.url}`)).toEqual([
      `POST ${BASE}/questions`, `GET ${BASE}/questions/q1`, `PUT ${BASE}/questions/q1`, `PUT ${BASE}/questions/q1?asNew=true`, `DELETE ${BASE}/questions/q1`,
    ]);
    expect(calls[0]!.body).toEqual(input);
  });

  it('imágenes: ticket y cierre', async () => {
    const calls = stub();
    await bankApi.requestImageUpload('c 1', { filename: 'a.png', contentType: 'image/png', sizeBytes: 5 });
    await bankApi.completeImage('c 1', 'a1');
    expect(calls[0]).toMatchObject({ method: 'POST', url: `${BASE}/images`, body: { filename: 'a.png', contentType: 'image/png', sizeBytes: 5 } });
    expect(calls[1]).toMatchObject({ method: 'POST', url: `${BASE}/images/a1/complete` });
  });

  it('copia e importación', async () => {
    const calls = stub();
    await bankApi.copySources('c 1');
    await bankApi.copy('c 1', { fromCourseId: 'c2', questionIds: ['q1'], categoryIds: [], targetCategoryId: null });
    await bankApi.importPreview('c 1', new File(['x'], 'b.gift'));
    await bankApi.importConfirm('c 1', { token: 't', targetCategoryId: 'k1' });
    expect(calls.map((c) => `${c.method} ${c.url}`)).toEqual([`GET ${BASE}/copy-sources`, `POST ${BASE}/copy`, `POST ${BASE}/import/preview`, `POST ${BASE}/import/confirm`]);
    expect((calls[2]!.body as FormData).get('file')).toBeInstanceOf(File);
    expect(calls[3]!.body).toEqual({ token: 't', targetCategoryId: 'k1' });
  });
});
