import { describe, expect, it } from 'vitest';
import type { MaterialItemDto, MaterialSectionDto } from '@/lib/api/types';
import type { CourseProgress } from '@/lib/progress/types';
import { flattenItems } from './outline';
import { classroomRedirect, continueTarget, firstParam, itemState, learnHref } from './classroom';

const item = (id: string): MaterialItemDto => ({ id, sectionId: 's1', kind: 'LINK', block: 'RESOURCES', title: id, position: 0, status: 'PUBLISHED', publishAt: null,
  visibleToStudents: true, file: null, link: { url: 'https://example.org' }, video: null });
const section: MaterialSectionDto = { id: 's1', title: 'S', summary: '', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items: [item('a'), item('b'), item('c')] };
const flat = flattenItems([section]);
const progress = (items: Array<{ itemId: string; completed: boolean; position: number }>, tracked = true): CourseProgress =>
  ({ tracked, course: { done: 0, total: 3, percent: 0 }, sections: [], items });

describe('itemState', () => {
  it('distingue hecho, en curso y pendiente', () => {
    const p = progress([{ itemId: 'a', completed: true, position: 0 }, { itemId: 'b', completed: false, position: 42 }]);
    expect(itemState('a', p)).toBe('done');
    expect(itemState('b', p)).toBe('inProgress');
    expect(itemState('c', p)).toBe('pending');
  });
  it('sin progreso o sin seguimiento todo es pendiente', () => {
    expect(itemState('a', undefined)).toBe('pending');
    expect(itemState('a', progress([{ itemId: 'a', completed: true, position: 0 }], false))).toBe('pending');
  });
});

describe('continueTarget', () => {
  it('prefiere el primer ítem en curso', () => {
    const p = progress([{ itemId: 'a', completed: true, position: 0 }, { itemId: 'c', completed: false, position: 10 }]);
    expect(continueTarget(flat, p)?.item.id).toBe('c');
  });
  it('si no hay en curso, el primer pendiente', () => {
    const p = progress([{ itemId: 'a', completed: true, position: 0 }]);
    expect(continueTarget(flat, p)?.item.id).toBe('b');
  });
  it('con todo completo vuelve al primero', () => {
    const p = progress(['a', 'b', 'c'].map((id) => ({ itemId: id, completed: true, position: 0 })));
    expect(continueTarget(flat, p)?.item.id).toBe('a');
  });
  it('sin progreso o sin seguimiento, el primero; sin ítems, undefined', () => {
    expect(continueTarget(flat, undefined)?.item.id).toBe('a');
    expect(continueTarget(flat, progress([], false))?.item.id).toBe('a');
    expect(continueTarget([], undefined)).toBeUndefined();
  });
});

describe('learnHref', () => {
  it('codifica el curso y añade solo lo presente', () => {
    expect(learnHref('c 1')).toBe('/courses/c%201/learn');
    expect(learnHref('c1', { item: 'i1', t: '90' })).toBe('/courses/c1/learn?item=i1&t=90');
    expect(learnHref('c1', { item: 'i1', preview: true })).toBe('/courses/c1/learn?item=i1&preview=1');
  });
});

describe('firstParam', () => {
  it('devuelve el valor, el primero de una lista o undefined', () => {
    expect(firstParam('a')).toBe('a');
    expect(firstParam(['a', 'b'])).toBe('a');
    expect(firstParam([])).toBeUndefined();
    expect(firstParam(undefined)).toBeUndefined();
  });
});

describe('classroomRedirect', () => {
  it('manda al aula al estudiante con ?item', () => {
    expect(classroomRedirect('c1', { item: 'i1', t: '90' }, false)).toBe('/courses/c1/learn?item=i1&t=90');
  });
  it('no redirige a quien edita ni sin ?item', () => {
    expect(classroomRedirect('c1', { item: 'i1' }, true)).toBeNull();
    expect(classroomRedirect('c1', {}, false)).toBeNull();
  });
});
