import type { CourseMaterialDto, MaterialItemDto, MaterialSectionDto } from '@/lib/api/types';
import { applyItemMove, applySectionMove, filterByTitle, flattenItems, moveInArray } from './outline';

const item = (id: string, sectionId: string, title: string, position: number): MaterialItemDto => ({
  id, sectionId, kind: 'LINK', block: 'RESOURCES', title, position, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, file: null, link: { url: 'https://e.org' }, video: null,
});
const section = (id: string, title: string, position: number, items: MaterialItemDto[]): MaterialSectionDto => ({
  id, title, summary: '', position, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items,
});
const material: CourseMaterialDto = { courseId: 'c1', canEdit: true, sections: [
  section('s1', 'Unidad 1', 0, [item('a', 's1', 'Álgebra', 0), item('b', 's1', 'Geometría', 1)]),
  section('s2', 'Unidad 2', 1, [item('c', 's2', 'Cálculo', 0)]),
] };

describe('material outline', () => {
  it('moves inside an array clamping the target', () => {
    expect(moveInArray(['a', 'b', 'c'], 2, 0)).toEqual(['c', 'a', 'b']);
    expect(moveInArray(['a', 'b', 'c'], 0, 9)).toEqual(['b', 'c', 'a']);
  });

  it('flattens items in reading order', () => {
    expect(flattenItems(material.sections).map((f) => f.item.id)).toEqual(['a', 'b', 'c']);
  });

  it('reading order follows the block-grouped index, not the server order', () => {
    const mixed = section('s1', 'Unidad 1', 0, [item('a', 's1', 'A', 0), { ...item('x', 's1', 'X', 1), block: 'ACTIVITIES' }, item('b', 's1', 'B', 2)]);
    expect(flattenItems([mixed]).map((f) => f.item.id)).toEqual(['a', 'b', 'x']);
  });

  it('filters by title ignoring case and accents', () => {
    expect(filterByTitle(material.sections, 'algebra').map((s) => s.items.map((i) => i.id))).toEqual([['a']]);
    expect(filterByTitle(material.sections, 'UNIDAD 2')[0]!.items).toHaveLength(1);
    expect(filterByTitle(material.sections, 'zzz')).toEqual([]);
    expect(filterByTitle(material.sections, '  ')).toHaveLength(2);
  });

  it('applies optimistic moves with dense positions', () => {
    const moved = applyItemMove(material, 'b', 's2', 0);
    expect(moved.sections[0]!.items.map((i) => [i.id, i.position])).toEqual([['a', 0]]);
    expect(moved.sections[1]!.items.map((i) => [i.id, i.position, i.sectionId])).toEqual([['b', 0, 's2'], ['c', 1, 's2']]);
    expect(applySectionMove(material, 's2', 0).sections.map((s) => [s.id, s.position])).toEqual([['s2', 0], ['s1', 1]]);
    expect(applyItemMove(material, 'nope', 's2', 0)).toBe(material);
  });

  it('writes the block of the moved item when given, and keeps it otherwise', () => {
    expect(applyItemMove(material, 'b', 's2', 1, 'LIVE').sections[1]!.items.map((i) => [i.id, i.block])).toEqual([['c', 'RESOURCES'], ['b', 'LIVE']]);
    expect(applyItemMove(material, 'b', 's2', 1).sections[1]!.items[1]!.block).toBe('RESOURCES');
  });

  it('skips only locked placeholders when flattening; hidden draft sections stay for the editor', () => {
    const locked = { ...section('s3', 'Unidad 3', 2, [item('e', 's3', 'Programado', 0)]), visibleToStudents: false, status: 'SCHEDULED' as const };
    const draft = { ...section('s4', 'Unidad 4', 3, [item('d', 's4', 'Borrador', 0)]), visibleToStudents: false, status: 'DRAFT' as const };
    expect(flattenItems([...material.sections, locked, draft]).map((f) => f.item.id)).toEqual(['a', 'b', 'c', 'd']);
  });
});
