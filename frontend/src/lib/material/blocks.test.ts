import type { ItemBlock, MaterialItemDto, MaterialSectionDto } from '@/lib/api/types';
import { BLOCK_META, BLOCKS, groupByBlock, isLockedSection, toSectionPosition, unitNumber, unitTitle } from './blocks';

const item = (id: string, block: ItemBlock, position: number): MaterialItemDto => ({
  id, sectionId: 's1', kind: 'LINK', block, title: id, position, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, file: null, link: { url: 'https://e.org' }, video: null,
});
const section = (items: MaterialItemDto[], over: Partial<MaterialSectionDto> = {}): MaterialSectionDto => ({
  id: 's1', title: 'Unidad 1', summary: '', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items, ...over,
});
// a(RESOURCES,0) x(ACTIVITIES,1) b(RESOURCES,2) c(RESOURCES,3)
const mixed = section([item('a', 'RESOURCES', 0), item('x', 'ACTIVITIES', 1), item('b', 'RESOURCES', 2), item('c', 'RESOURCES', 3)]);
const ids = (xs: MaterialItemDto[]) => xs.map((i) => i.id);

describe('material blocks', () => {
  it('lists the five blocks in order with their metadata', () => {
    expect(BLOCKS).toEqual(['RESOURCES', 'ACTIVITIES', 'ASSESSMENT', 'PROJECT', 'LIVE']);
    expect(BLOCKS.map((b) => BLOCK_META[b].cover)).toEqual(['iris', 'sunset', 'sky', 'leaf', 'coral']);
    expect(BLOCK_META.LIVE.labelKey).toBe('block.LIVE');
  });

  it('groupByBlock keeps the five keys in order and the section order inside each one', () => {
    const groups = groupByBlock(mixed.items);
    expect(Object.keys(groups)).toEqual(['RESOURCES', 'ACTIVITIES', 'ASSESSMENT', 'PROJECT', 'LIVE']);
    expect(ids(groups.RESOURCES)).toEqual(['a', 'b', 'c']);
    expect(ids(groups.ACTIVITIES)).toEqual(['x']);
    expect(groups.ASSESSMENT).toEqual([]);
  });

  it('toSectionPosition: moving down inside the block skips an item of another block', () => {
    expect(toSectionPosition(mixed, 'a', 'RESOURCES', 1)).toBe(2);
    expect(toSectionPosition(mixed, 'c', 'RESOURCES', 0)).toBe(0);
  });

  it('toSectionPosition: end of block goes right after its last item; empty block goes to the section end', () => {
    expect(toSectionPosition(mixed, 'x', 'RESOURCES', 9)).toBe(3);      // sin x: a b c → tras c
    expect(toSectionPosition(mixed, 'a', 'RESOURCES', 2)).toBe(3);      // sin a: x b c → tras c
    expect(toSectionPosition(mixed, 'a', 'LIVE', 0)).toBe(3);           // apartado vacío: final de la sección sin el ítem
    expect(toSectionPosition(mixed, 'new', 'PROJECT', 0)).toBe(4);
  });

  it('toSectionPosition: moving into another block uses that block list without the item', () => {
    expect(toSectionPosition(mixed, 'x', 'RESOURCES', 1)).toBe(1);      // sin x: a b c → antes de b
    expect(toSectionPosition(mixed, 'b', 'ACTIVITIES', 0)).toBe(1);     // sin b: a x c → antes de x
    expect(toSectionPosition(mixed, 'b', 'ACTIVITIES', 1)).toBe(2);     // tras x
  });

  it('numbers units from one', () => {
    expect(unitNumber({ position: 2 })).toBe(3);
  });

  it('unitTitle hides the overline for "Sección 3" and "Unidad 3" and keeps it for "Funciones lineales"', () => {
    const t = (key: string, values?: Record<string, string | number>) => `${key}:${values?.n}`;
    expect(unitTitle({ title: 'Sección 3', position: 2 }, t)).toEqual({ heading: 'unitN:3', overline: null });
    expect(unitTitle({ title: 'unidad 3', position: 2 }, t)).toEqual({ heading: 'unitN:3', overline: null });
    expect(unitTitle({ title: 'Seccion 7', position: 2 }, t)).toEqual({ heading: 'unitN:3', overline: null });
    expect(unitTitle({ title: 'Funciones lineales', position: 2 }, t)).toEqual({ heading: 'Funciones lineales', overline: 'unitN:3' });
  });

  it('isLockedSection is true only for scheduled placeholders', () => {
    expect(isLockedSection(section([], { visibleToStudents: false, status: 'SCHEDULED' }))).toBe(true);
    expect(isLockedSection(section([], { visibleToStudents: true, status: 'SCHEDULED' }))).toBe(false);
    expect(isLockedSection(section([], { visibleToStudents: false, status: 'DRAFT' }))).toBe(false);
    expect(isLockedSection(section([]))).toBe(false);
  });
});
