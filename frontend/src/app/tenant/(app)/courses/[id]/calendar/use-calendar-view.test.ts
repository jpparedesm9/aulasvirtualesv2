import { act, renderHook } from '@testing-library/react';
import { useCalendarView } from './use-calendar-view';

// La dirección real del documento: la vista se lee de `?vista=` al montar.
vi.mock('next/navigation', () => ({ useSearchParams: () => new URLSearchParams(window.location.search) }));

beforeEach(() => window.history.replaceState(null, '', '/courses/c1?tab=calendar'));

describe('useCalendarView', () => {
  it('defaults to the agenda', () => {
    const { result } = renderHook(() => useCalendarView());
    expect(result.current.view).toBe('agenda');
  });

  it('starts in month view when the address carries ?vista=mes', () => {
    window.history.replaceState(null, '', '/courses/c1?tab=calendar&vista=mes');
    const { result } = renderHook(() => useCalendarView());
    expect(result.current.view).toBe('month');
  });

  it('ignores an unknown ?vista= value', () => {
    window.history.replaceState(null, '', '/courses/c1?tab=calendar&vista=semana');
    const { result } = renderHook(() => useCalendarView());
    expect(result.current.view).toBe('agenda');
  });

  it('setView("month") writes ?vista=mes without adding a history entry and keeps the other parameters', () => {
    window.history.replaceState(null, '', '/courses/c1?tab=calendar&evento=e1');
    const length = window.history.length;
    const { result } = renderHook(() => useCalendarView());
    act(() => result.current.setView('month'));
    expect(result.current.view).toBe('month');
    expect(window.location.search).toBe('?tab=calendar&evento=e1&vista=mes');
    expect(window.history.length).toBe(length);
  });

  it('setView("agenda") removes the parameter', () => {
    window.history.replaceState(null, '', '/courses/c1?tab=calendar&vista=mes');
    const { result } = renderHook(() => useCalendarView());
    act(() => result.current.setView('agenda'));
    expect(result.current.view).toBe('agenda');
    expect(window.location.search).toBe('?tab=calendar');
  });

  it('follows the browser back and forward buttons', () => {
    const { result } = renderHook(() => useCalendarView());
    act(() => {
      window.history.replaceState(null, '', '/courses/c1?tab=calendar&vista=mes');
      window.dispatchEvent(new PopStateEvent('popstate'));
    });
    expect(result.current.view).toBe('month');
  });
});
