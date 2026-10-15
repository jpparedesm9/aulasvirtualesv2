'use client';
import dynamic from 'next/dynamic';
import { DialogLoading } from '@/components/ui/dialog-loading';
import { Skeleton } from '@/components/ui/skeleton';

const loading = () => <div className="grid gap-5" aria-hidden><Skeleton className="h-10 w-64" /><Skeleton className="h-24" /><Skeleton className="h-24" /></div>;

/** El calendario y su cliente de datos van en su propio chunk (presupuesto de bundle de la ficha del curso). */
export const LazyCalendarTab = dynamic(() => import('./calendar-tab').then((m) => m.CalendarTab), { loading });
/** El formulario de crear o editar un evento se descarga al abrirlo. */
export const LazyEventDialog = dynamic(() => import('./event-dialog').then((m) => m.EventDialog), { loading: () => <DialogLoading /> });
