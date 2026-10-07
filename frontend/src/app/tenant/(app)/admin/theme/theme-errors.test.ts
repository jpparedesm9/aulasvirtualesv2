import { parseProblem } from '@/lib/api/problem';

it('THEME_INVALID detail becomes a field error keyed by token path', async () => {
  const res = new Response(JSON.stringify({ status: 422, code: 'THEME_INVALID', detail: 'La personalización del tema no es válida: color.bg.foo: clave desconocida' }), { status: 422, headers: { 'content-type': 'application/problem+json' } });
  expect((await parseProblem(res)).fieldErrors).toEqual({ 'color.bg.foo': 'clave desconocida' });
});
