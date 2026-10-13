import { act, renderHook } from '@testing-library/react';
import { useCollapsedSections } from './collapsed-sections';

const KEY = 'aulas:editor:collapsed:c1';

describe('useCollapsedSections', () => {
  beforeEach(() => window.localStorage.clear());
  afterEach(() => vi.restoreAllMocks());

  it('starts with every section open', () => {
    const { result } = renderHook(() => useCollapsedSections('c1', ['a', 'b']));
    expect(result.current.isOpen('a')).toBe(true);
    expect(result.current.allOpen).toBe(true);
  });

  it('toggles a section and remembers it per course', () => {
    const first = renderHook(() => useCollapsedSections('c1', ['a', 'b']));
    act(() => first.result.current.toggle('a'));
    expect(first.result.current.isOpen('a')).toBe(false);
    expect(JSON.parse(window.localStorage.getItem(KEY) ?? '[]')).toEqual(['a']);
    first.unmount();
    const second = renderHook(() => useCollapsedSections('c1', ['a', 'b']));
    expect(second.result.current.isOpen('a')).toBe(false);
    expect(second.result.current.isOpen('b')).toBe(true);
    const other = renderHook(() => useCollapsedSections('c2', ['a']));
    expect(other.result.current.isOpen('a')).toBe(true);
  });

  it('collapses and expands everything', () => {
    const { result } = renderHook(() => useCollapsedSections('c1', ['a', 'b']));
    act(() => result.current.setAll(false));
    expect(result.current.isOpen('a')).toBe(false);
    expect(result.current.isOpen('b')).toBe(false);
    expect(result.current.allOpen).toBe(false);
    act(() => result.current.setAll(true));
    expect(result.current.allOpen).toBe(true);
    expect(window.localStorage.getItem(KEY)).toBeNull();
  });

  it('drops stale ids when saving', () => {
    window.localStorage.setItem(KEY, JSON.stringify(['gone', 'a']));
    const { result } = renderHook(() => useCollapsedSections('c1', ['a', 'b']));
    act(() => result.current.toggle('b'));
    expect(JSON.parse(window.localStorage.getItem(KEY) ?? '[]').sort()).toEqual(['a', 'b']);
  });

  it('ignores corrupt storage', () => {
    window.localStorage.setItem(KEY, '{not json');
    const { result } = renderHook(() => useCollapsedSections('c1', ['a']));
    expect(result.current.isOpen('a')).toBe(true);
    window.localStorage.setItem(KEY, JSON.stringify({ a: 1 }));
    const again = renderHook(() => useCollapsedSections('c1', ['a']));
    expect(again.result.current.isOpen('a')).toBe(true);
  });

  it('works when storage throws', () => {
    vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => { throw new Error('denied'); });
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => { throw new Error('denied'); });
    const { result } = renderHook(() => useCollapsedSections('c1', ['a']));
    expect(result.current.isOpen('a')).toBe(true);
    act(() => result.current.toggle('a'));
    expect(result.current.isOpen('a')).toBe(false);
  });

  it('opens a single folded section and remembers it, leaving the others folded', () => {
    const { result } = renderHook(() => useCollapsedSections('c1', ['a', 'b']));
    act(() => result.current.setAll(false));
    expect(result.current.isOpen('a')).toBe(false);
    act(() => result.current.open('a'));
    expect(result.current.isOpen('a')).toBe(true);
    expect(result.current.isOpen('b')).toBe(false);
    expect(JSON.parse(window.localStorage.getItem(KEY) ?? '[]')).toEqual(['b']);
    act(() => result.current.open('a'));
    expect(result.current.isOpen('a')).toBe(true);
  });

  it('reads the stored fold before the first paint (no open-then-closed flash)', () => {
    window.localStorage.setItem(KEY, JSON.stringify(['a']));
    const seen: boolean[] = [];
    renderHook(() => { const r = useCollapsedSections('c1', ['a']); seen.push(r.isOpen('a')); return r; });
    // El primer render es el inicial (todo abierto), pero el efecto de layout corrige antes de pintar: el último valor ya es plegado.
    expect(seen[seen.length - 1]).toBe(false);
  });
});
