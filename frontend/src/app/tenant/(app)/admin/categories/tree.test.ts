import type { CategoryDto } from '@/lib/api/types';
import { descendantIds, flattenTree } from './tree';

const cat = (id: string, parentId: string | null, name = id, sortOrder = 0): CategoryDto => ({ id, parentId, name, idNumber: null, description: '', visible: true, sortOrder });

describe('category tree', () => {
  it('orders children under their parent with depth', () => {
    const rows = flattenTree([cat('b', 'a'), cat('a', null), cat('c', null, 'Z'), cat('d', 'b')]);
    expect(rows.map((r) => `${r.depth}:${r.category.id}`)).toEqual(['0:a', '1:b', '2:d', '0:c']);
  });

  it('keeps categories whose parent is not visible at the root', () => {
    expect(flattenTree([cat('x', 'missing')]).map((r) => r.depth)).toEqual([0]);
  });

  it('computes descendants including the category itself', () => {
    expect([...descendantIds([cat('a', null), cat('b', 'a'), cat('c', 'b'), cat('d', null)], 'a')].sort()).toEqual(['a', 'b', 'c']);
  });
});
