'use client';
import { type ComponentType, Suspense, lazy } from 'react';
import { DialogLoading } from '@/components/ui/dialog-loading';

/**
 * Los diálogos de matrícula (matricular, importar, editar una matrícula, crear o editar un método) se descargan al abrirlos por primera
 * vez. Van con `React.lazy` y no con `next/dynamic`: solo se montan al pulsar su botón (nunca al cargar la ficha), así que según la REGLA
 * de `scripts/check-bundle.mjs` quedan fuera del presupuesto de `/tenant/courses/[id]`, como `LazyEventDialog` en `calendar/lazy.tsx`.
 */
function lazyDialog<P extends object>(load: () => Promise<ComponentType<P>>) {
  const Dialog = lazy(() => load().then((c) => ({ default: c })));
  return function LazyDialog(props: P) {
    return <Suspense fallback={<DialogLoading />}><Dialog {...props} /></Suspense>;
  };
}

export const LazyEnrolDialog = lazyDialog(() => import('./enrol-dialog').then((m) => m.EnrolDialog));
export const LazyImportDialog = lazyDialog(() => import('./import-dialog').then((m) => m.ImportDialog));
export const LazyEditEnrollmentDialog = lazyDialog(() => import('./edit-enrollment-dialog').then((m) => m.EditEnrollmentDialog));
export const LazyMethodDialog = lazyDialog(() => import('./method-dialog').then((m) => m.MethodDialog));
