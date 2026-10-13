import { assignmentApi } from './api';

function stub(body: unknown = {}) {
  const calls: Array<{ method: string; url: string; body: unknown }> = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (url, init) => {
    calls.push({ method: String(init?.method ?? 'GET'), url: String(url), body: init?.body ? JSON.parse(String(init.body)) : undefined });
    return new Response(JSON.stringify(body), { status: 200 });
  });
  return calls;
}

describe('assignmentApi', () => {
  afterEach(() => vi.restoreAllMocks());

  it('reads the assignment through the BFF', async () => {
    const calls = stub();
    await assignmentApi.get('c 1', 'i1');
    expect(calls[0]).toMatchObject({ method: 'GET', url: '/bff/tenant/courses/c%201/assignments/i1' });
  });

  it('reads the effective file cap from /limits', async () => {
    const calls = stub({ maxFileBytes: 26214400 });
    await expect(assignmentApi.limits('c1')).resolves.toEqual({ maxFileBytes: 26214400 });
    expect(calls[0]).toMatchObject({ method: 'GET', url: '/bff/tenant/courses/c1/assignments/limits' });
  });

  it('creates under the section and always sends the three dates on update', async () => {
    const calls = stub();
    await assignmentApi.create('c1', 's1', { title: 'T', instructions: 'x', acceptFiles: true, acceptText: false, acceptLink: false, maxPoints: 10 });
    await assignmentApi.update('c1', 'i1', { title: 'N', openAt: null, dueAt: '2026-10-20T10:00:00Z', cutoffAt: null });
    expect(calls[0]).toMatchObject({ method: 'POST', url: '/bff/tenant/courses/c1/assignments/sections/s1' });
    expect(calls[1]).toMatchObject({ method: 'PATCH', url: '/bff/tenant/courses/c1/assignments/i1', body: { title: 'N', openAt: null, dueAt: '2026-10-20T10:00:00Z', cutoffAt: null } });
  });

  it('submits with PUT /submission and nulls the absent fields', async () => {
    const calls = stub();
    await assignmentApi.submit('c1', 'i1', { text: 'hola', assetIds: ['a1'] });
    expect(calls[0]).toMatchObject({ method: 'PUT', url: '/bff/tenant/courses/c1/assignments/i1/submission', body: { text: 'hola', linkUrl: null, assetIds: ['a1'] } });
  });

  it('upload ticket and complete point at /attachments', async () => {
    const calls = stub();
    await assignmentApi.requestUpload('c1', 'i1', { filename: 'a.pdf', contentType: 'application/pdf', sizeBytes: 5 });
    await assignmentApi.completeUpload('c1', 'i1', 'a1');
    expect(calls[0]).toMatchObject({ method: 'POST', url: '/bff/tenant/courses/c1/assignments/i1/attachments' });
    expect(calls[1]).toMatchObject({ method: 'POST', url: '/bff/tenant/courses/c1/assignments/i1/attachments/a1/complete' });
  });

  it('lists submissions with status and cursor, omitting the empty ones', async () => {
    const calls = stub({ items: [], nextCursor: null });
    await assignmentApi.submissions('c1', 'i1', 'GRADED', 'cur sor');
    await assignmentApi.submissions('c1', 'i1', null);
    expect(calls[0]!.url).toBe('/bff/tenant/courses/c1/assignments/i1/submissions?status=GRADED&cursor=cur%20sor');
    expect(calls[1]!.url).toBe('/bff/tenant/courses/c1/assignments/i1/submissions');
  });

  it('grades with PUT and returns with DELETE on the same path', async () => {
    const calls = stub();
    await assignmentApi.grade('c1', 'i1', 'u1', { points: 7.5, feedback: 'bien' });
    await assignmentApi.returnSubmission('c1', 'i1', 'u1');
    await assignmentApi.submission('c1', 'i1', 'u1');
    expect(calls[0]).toMatchObject({ method: 'PUT', url: '/bff/tenant/courses/c1/assignments/i1/submissions/u1/grade', body: { points: 7.5, feedback: 'bien' } });
    expect(calls[1]).toMatchObject({ method: 'DELETE', url: '/bff/tenant/courses/c1/assignments/i1/submissions/u1/grade' });
    expect(calls[2]).toMatchObject({ method: 'GET', url: '/bff/tenant/courses/c1/assignments/i1/submissions/u1' });
  });
});
