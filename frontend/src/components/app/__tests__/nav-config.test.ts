import { Home } from 'lucide-react';
import { containsActive, group, isActive, itemActive } from '../nav-config';

describe('isActive', () => {
  it('exact matches only the same path', () => {
    expect(isActive('/', '/', true)).toBe(true);
    expect(isActive('/', '/admin', true)).toBe(false);
  });
  it('prefix matches the path and its children on segment boundaries', () => {
    expect(isActive('/admin', '/admin')).toBe(true);
    expect(isActive('/admin', '/admin/users')).toBe(true);
    expect(isActive('/admin', '/administration')).toBe(false);
    expect(isActive('/admin/users', '/admin')).toBe(false);
  });
});

describe('itemActive / containsActive / group', () => {
  const item = (href: string, also?: string[]) => ({ href, label: href, icon: Home, also });
  it('counts the extra routes in `also` as the entry', () => {
    expect(itemActive(item('/console/ai', ['/console/settings/ai']), '/console/settings/ai')).toBe(true);
    expect(itemActive(item('/console/ai'), '/console/settings/ai')).toBe(false);
  });
  it('a group is active when one of its leaves is', () => {
    const entries = group('g', 'G', Home, [item('/a'), item('/b')]);
    expect(containsActive(entries, '/b/1')).toBe(true);
    expect(containsActive(entries, '/c')).toBe(false);
  });
  it('a group with one item collapses to that item and an empty one disappears', () => {
    expect(group('g', 'G', Home, [item('/a')])).toEqual([item('/a')]);
    expect(group('g', 'G', Home, [])).toEqual([]);
  });
});
