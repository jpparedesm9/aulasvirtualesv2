'use client';
import { useSearchParams } from 'next/navigation';
import { useCallback, useEffect, useState } from 'react';
import { VIEW_PARAM } from '@/lib/community/constants';

export type CalendarView = 'agenda' | 'month';
/** Valor de `?vista=` de la vista de mes; la agenda es la de por defecto y no lleva parámetro. */
const MONTH_VALUE = 'mes';

const read = (search: string): CalendarView => (new URLSearchParams(search).get(VIEW_PARAM) === MONTH_VALUE ? 'month' : 'agenda');

/**
 * Qué vista del calendario está activa (`?vista=mes`; sin parámetro, la agenda), como `useOpenEvent` con el evento abierto. Cambiar de vista
 * reemplaza la entrada del historial en vez de apilar otra (alternar no es navegar), respeta el resto de parámetros (`?tab=`, `?evento=`)
 * y «atrás» / «adelante» del navegador sincronizan el estado.
 */
export function useCalendarView() {
  const params = useSearchParams();
  const [view, setViewState] = useState<CalendarView>(() => read(params.toString()));

  useEffect(() => {
    const sync = () => setViewState(read(window.location.search));
    window.addEventListener('popstate', sync);
    return () => window.removeEventListener('popstate', sync);
  }, []);

  const setView = useCallback((next: CalendarView) => {
    const url = new URL(window.location.href);
    if (next === 'month') url.searchParams.set(VIEW_PARAM, MONTH_VALUE);
    else url.searchParams.delete(VIEW_PARAM);
    window.history.replaceState(null, '', url);
    setViewState(next);
  }, []);

  return { view, setView };
}
