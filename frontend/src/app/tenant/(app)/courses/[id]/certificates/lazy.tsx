'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui/skeleton';

const loading = () => <div className="grid gap-5" aria-hidden><Skeleton className="h-10 w-64" /><Skeleton className="h-48" /></div>;

/** La pantalla de certificados va en su propio chunk (presupuesto de bundle por ruta). */
export const LazyCertificatesView = dynamic(() => import('./certificates-view').then((m) => m.CertificatesView), { loading });
