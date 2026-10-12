'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui/skeleton';

const loading = () => <div className="grid gap-5" aria-hidden><Skeleton className="h-10 w-64" /><Skeleton className="h-10" /><Skeleton className="h-24" /></div>;

/** La búsqueda y su cliente de datos van en su propio chunk (presupuesto de bundle por ruta). */
export const LazySearch = dynamic(() => import('./search-view').then((m) => m.SearchView), { loading });
