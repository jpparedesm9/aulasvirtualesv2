'use client';
import dynamic from 'next/dynamic';
import { type ComponentType, type ReactNode, Suspense, lazy } from 'react';
import { DialogLoading } from '@/components/ui/dialog-loading';
import { Skeleton } from '@/components/ui/skeleton';

const loading = () => <div className="grid gap-5" aria-hidden><Skeleton className="h-10 w-64" /><Skeleton className="h-48" /></div>;

/** La pantalla va en su propio chunk (presupuesto de bundle por ruta). */
export const LazyCertificatesAdminView = dynamic(() => import('./certificates-admin-view').then((m) => m.CertificatesAdminView), { loading });

/** Lo que solo se usa tras un clic se descarga entonces: `React.lazy` y solo se monta tras el clic (como `courses/[id]/lazy.tsx`). */
function lazyPart<P extends object>(load: () => Promise<ComponentType<P>>, fallback: ReactNode) {
  const Part = lazy(() => load().then((c) => ({ default: c })));
  return function LazyPart(props: P) {
    return <Suspense fallback={fallback}><Part {...props} /></Suspense>;
  };
}

/** El editor (formulario, miniaturas de estilo, subida de imágenes y vista previa) no se monta hasta pulsar «Nueva plantilla», «Editar» o «Duplicar». */
export const LazyTemplateEditor = lazyPart(() => import('./template-editor').then((m) => m.TemplateEditor), loading());
export const LazyDeleteTemplateDialog = lazyPart(() => import('./delete-template-dialog').then((m) => m.DeleteTemplateDialog), <DialogLoading />);
export const LazyRevokeDialog = lazyPart(() => import('./revoke-dialog').then((m) => m.RevokeDialog), <DialogLoading />);
