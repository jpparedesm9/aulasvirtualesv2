import { act, renderHook } from '@testing-library/react';
import { beginNavigation, NAV_DELAYS, useDelayedFlag, usePendingNavigation } from './pending';

describe('navigation pending store', () => {
  it('is pending while at least one navigation is in flight (reference counted)', () => {
    const { result } = renderHook(() => usePendingNavigation());
    expect(result.current).toBe(false);
    let end1 = () => {};
    let end2 = () => {};
    act(() => { end1 = beginNavigation(); end2 = beginNavigation(); });
    expect(result.current).toBe(true);
    act(() => end1());
    expect(result.current).toBe(true);
    act(() => { end2(); end2(); });                       // soltar dos veces no resta de más
    expect(result.current).toBe(false);
  });
});

describe('useDelayedFlag', () => {
  beforeEach(() => vi.useFakeTimers());
  afterEach(() => vi.useRealTimers());

  it('turns on only after the flag stayed on for the whole delay', () => {
    const { result, rerender } = renderHook(({ on }) => useDelayedFlag(on, 400), { initialProps: { on: false } });
    rerender({ on: true });
    act(() => { vi.advanceTimersByTime(399); });
    expect(result.current).toBe(false);
    act(() => { vi.advanceTimersByTime(1); });
    expect(result.current).toBe(true);
  });

  it('never turns on for a fast navigation and turns off as soon as it ends', () => {
    const { result, rerender } = renderHook(({ on }) => useDelayedFlag(on, 400), { initialProps: { on: false } });
    rerender({ on: true });
    act(() => { vi.advanceTimersByTime(200); });
    rerender({ on: false });
    act(() => { vi.advanceTimersByTime(1000); });
    expect(result.current).toBe(false);
    rerender({ on: true });
    act(() => { vi.advanceTimersByTime(400); });
    expect(result.current).toBe(true);
    rerender({ on: false });
    expect(result.current).toBe(false);
  });

  it('uses the agreed thresholds', () => {
    expect(NAV_DELAYS).toEqual({ item: 150, bar: 400, skeleton: 1000 });
  });
});
