'use client';
import dynamic from 'next/dynamic';
import { type ComponentProps, Suspense, lazy } from 'react';
import { DialogLoading } from '@/components/ui/dialog-loading';
import { Skeleton } from '@/components/ui/skeleton';

const loading = () => <div className="grid gap-5" aria-hidden><Skeleton className="h-10 w-64" /><Skeleton className="h-24" /><Skeleton className="h-24" /></div>;

/** El calendario y su cliente de datos van en su propio chunk (presupuesto de bundle de la ficha del curso). */
export const LazyCalendarTab = dynamic(() => import('./calendar-tab').then((m) => m.CalendarTab), { loading });
/**
 * El formulario de crear o editar un evento se descarga al abrirlo. Va con `React.lazy` y no con `next/dynamic`: no se monta al cargar
 * la ficha (solo al pulsar «Nuevo evento» o «Editar»), así que según la REGLA de `scripts/check-bundle.mjs` queda fuera del presupuesto
 * de la ruta; con `next/dynamic` el script contaría su chunk (`zod`, `Composer`, selector de zona, portada) en `/tenant/courses/[id]`.
 */
const EventDialog = lazy(() => import('./event-dialog').then((m) => ({ default: m.EventDialog })));
export function LazyEventDialog(props: ComponentProps<typeof EventDialog>) {
  return <Suspense fallback={<DialogLoading />}><EventDialog {...props} /></Suspense>;
}

/**
 * La vista de mes se monta al elegir «Mes» (la agenda es la vista por defecto) o al abrir un enlace directo con `?vista=mes`. Va con `React.lazy`
 * y no cuenta en el presupuesto de la ruta: lo que mide es la carga por defecto, y el enlace directo es la excepción que fija la spec de la
 * fase 3 (§3A «Presupuesto»; ver la EXCEPCIÓN en `scripts/check-bundle.mjs`). Con `next/dynamic` el script contaría su chunk en `/tenant/courses/[id]`.
 */
const MonthView = lazy(() => import('./month-view').then((m) => ({ default: m.MonthView })));
export function LazyMonthView(props: ComponentProps<typeof MonthView>) {
  return (
    <Suspense fallback={<div className="grid gap-5" aria-hidden><Skeleton className="h-8 w-48" /><Skeleton className="h-96" /></div>}>
      <MonthView {...props} />
    </Suspense>
  );
}
