'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui/skeleton';

const loading = () => <div className="grid gap-5" aria-hidden><Skeleton className="h-10 w-64" /><Skeleton className="h-64" /></div>;

/** El banco va en su propio chunk (se monta al cargar, así que cuenta en el presupuesto); sus diálogos van aparte con `React.lazy`. */
export const LazyBankView = dynamic(() => import('./bank-view').then((m) => m.BankView), { loading });
