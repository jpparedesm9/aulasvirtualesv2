'use client';
import dynamic from 'next/dynamic';
import { useTranslations } from 'next-intl';
import { type ComponentProps, Suspense, lazy } from 'react';
import { DialogLoading } from '@/components/ui/dialog-loading';
import { Skeleton } from '@/components/ui/skeleton';

function CalendarLoading() {
  const tc = useTranslations('common');
  return <div className="grid gap-5" role="status" aria-label={tc('loading')}><Skeleton className="h-10 w-64" /><Skeleton className="h-24" /><Skeleton className="h-24" /></div>;
}

/** El calendario y su cliente de datos van en su propio chunk (presupuesto de bundle de la ficha del curso). */
export const LazyCalendarTab = dynamic(() => import('./calendar-tab').then((m) => m.CalendarTab), { loading: CalendarLoading });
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
 * La lista de asistentes se descarga al pulsar «Ver asistentes» en el detalle (solo editores). Va con `React.lazy`: no se monta al cargar
 * la ficha ni con el enlace `?evento=`, así que queda fuera del presupuesto de la ruta según la REGLA de `scripts/check-bundle.mjs`.
 */
const AttendeesPanel = lazy(() => import('./attendees-panel').then((m) => ({ default: m.AttendeesPanel })));
export function LazyAttendeesPanel(props: ComponentProps<typeof AttendeesPanel>) {
  return <Suspense fallback={<Skeleton className="h-16" />}><AttendeesPanel {...props} /></Suspense>;
}

/**
 * Las grabaciones del evento (lista, reproductor y diálogo de publicar, con su selector de secciones) se descargan al pulsar «Ver grabaciones» en el
 * detalle de una reunión en la plataforma (solo editores). Van con `React.lazy`: no se montan al cargar la ficha, así que quedan fuera del presupuesto
 * de la ruta según la REGLA de `scripts/check-bundle.mjs`.
 */
const RecordingsPanel = lazy(() => import('./recordings-panel').then((m) => ({ default: m.RecordingsPanel })));
export function LazyRecordingsPanel(props: ComponentProps<typeof RecordingsPanel>) {
  return <Suspense fallback={<Skeleton className="h-16" />}><RecordingsPanel {...props} /></Suspense>;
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
