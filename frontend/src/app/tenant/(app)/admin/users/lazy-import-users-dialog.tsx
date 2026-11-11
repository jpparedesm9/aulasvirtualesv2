'use client';
import { Suspense, lazy } from 'react';
import { DialogLoading } from '@/components/ui/dialog-loading';
import type { ImportUsersDialogProps } from './import-users-dialog';

const Dialog = lazy(() => import('./import-users-dialog').then((m) => ({ default: m.ImportUsersDialog })));

/**
 * «Importar usuarios» se descarga al pulsar su botón. Va con `React.lazy` y no con `next/dynamic`: solo se monta tras el clic (nunca al
 * cargar la lista), así que según la REGLA de `scripts/check-bundle.mjs` queda fuera del presupuesto de `/tenant/admin/users`, como los
 * diálogos de `courses/[id]/lazy.tsx`.
 */
export function LazyImportUsersDialog(props: ImportUsersDialogProps) {
  return <Suspense fallback={<DialogLoading />}><Dialog {...props} /></Suspense>;
}
