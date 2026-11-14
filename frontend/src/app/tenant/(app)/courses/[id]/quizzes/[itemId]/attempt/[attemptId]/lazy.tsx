'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui';

const loading = () => <div className="grid gap-5" aria-hidden><Skeleton className="h-10 w-64" /><Skeleton className="h-64" /></div>;

/** La pantalla del intento va en su propio chunk, fuera del aula (spec frente E entrega 2 §10: «cargada aparte para no pesar en el aula»). */
export const LazyAttemptView = dynamic(() => import('./attempt-view').then((m) => m.AttemptView), { loading });
