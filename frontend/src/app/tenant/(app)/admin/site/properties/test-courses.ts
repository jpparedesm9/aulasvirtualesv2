import { vi } from 'vitest';
import type { CourseDto } from '@/lib/api/types';

export const uuid = (n: number) => `00000000-0000-4000-8000-${String(n).padStart(12, '0')}`;
export const course = (n: number, over: Partial<CourseDto> = {}): CourseDto => ({ id: uuid(n), categoryId: null, shortName: `C${n}`, fullName: `Curso ${n}`, idNumber: null, summary: '', visible: true, startAt: null, endAt: null, groupMode: 'NONE', periodId: null, readOnly: false, ...over });
export const COURSES = [course(1, { fullName: 'Álgebra', shortName: 'ALG' }), course(2, { fullName: 'Biología', shortName: 'BIO', visible: false }), course(3, { fullName: 'Cálculo', shortName: 'CAL' })];

export let requests: string[];
/** Catálogo falso de `tenant/courses` (filtra por `query`; `fail` responde 500). */
export function mockCourses(list: CourseDto[], { fail = false, cap = 100 }: { fail?: boolean; cap?: number } = {}) {
  requests = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
    const url = new URL(String(input), 'http://x.test');
    requests.push(url.pathname + url.search);
    if (fail) return Response.json({ status: 500, code: 'X' }, { status: 500, headers: { 'content-type': 'application/problem+json' } });
    const byId = /\/tenant\/courses\/([^/]+)$/.exec(url.pathname);
    if (byId) {
      const found = list.find((c) => c.id === byId[1]);
      return found ? Response.json(found) : Response.json({ status: 404, code: 'NOT_FOUND' }, { status: 404, headers: { 'content-type': 'application/problem+json' } });
    }
    const q = (url.searchParams.get('query') ?? '').toLowerCase();
    const content = list.filter((c) => !q || c.fullName.toLowerCase().includes(q) || c.shortName.toLowerCase().includes(q)).slice(0, cap);
    return Response.json({ content, totalElements: content.length, page: 0, size: 100 });
  });
}
