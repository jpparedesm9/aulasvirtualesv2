'use client';
import dynamic from 'next/dynamic';
import { type ComponentType, Suspense, lazy } from 'react';
import { DialogLoading } from '@/components/ui/dialog-loading';
import { Skeleton } from '@/components/ui/skeleton';

const loading = () => <div className="grid gap-5" aria-hidden><Skeleton className="h-10 w-64" /><Skeleton className="h-48" /></div>;

/** La pantalla de paralelos va en su propio chunk (presupuesto de bundle por ruta). */
export const LazyGroupsView = dynamic(() => import('./groups-view').then((m) => m.GroupsView), { loading });

/** Los diálogos se descargan al abrirlos por primera vez: van con `React.lazy` y solo se montan tras el clic (como `courses/[id]/lazy.tsx`). */
function lazyDialog<P extends object>(load: () => Promise<ComponentType<P>>) {
  const Dialog = lazy(() => load().then((c) => ({ default: c })));
  return function LazyDialog(props: P) {
    return <Suspense fallback={<DialogLoading />}><Dialog {...props} /></Suspense>;
  };
}

export const LazyGroupDialog = lazyDialog(() => import('./group-dialog').then((m) => m.GroupDialog));
export const LazyAddMembersDialog = lazyDialog(() => import('./add-members-dialog').then((m) => m.AddMembersDialog));
export const LazyDeleteGroupDialog = lazyDialog(() => import('./delete-group-dialog').then((m) => m.DeleteGroupDialog));
