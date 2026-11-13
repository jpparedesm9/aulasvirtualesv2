'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui/skeleton';

const loading = () => <div className="grid gap-5" aria-hidden><Skeleton className="h-10 w-64" /><Skeleton className="h-64" /></div>;

/** La cuadrícula del libro va en su propio chunk (presupuesto de bundle por ruta). */
export const LazyGradebookView = dynamic(() => import('./gradebook-view').then((m) => m.GradebookView), { loading });

/** El editor de la estructura, para quien solo administra el curso (sin cuadrícula): se monta al cargar, así que cuenta en el presupuesto. */
export const LazyStructurePanel = dynamic(() => import('./structure-panel').then((m) => m.StructurePanel), { loading });

/** «Mis notas» del estudiante en la misma ruta: su propio chunk, sin la cuadrícula ni la estructura del docente. */
export const LazyMyGradesView = dynamic(() => import('./my-grades-view').then((m) => m.MyGradesView), { loading });
