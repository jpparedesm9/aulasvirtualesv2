'use client';
import { Eye } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { lazy, Suspense, useId, useState } from 'react';
import { ReadOnlyNotice } from '@/components/app/read-only-notice';
import { Alert, Badge, Button, Dialog, DialogContent, Link, Skeleton, Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui';
import { useScormStaff } from '@/lib/scorm/hooks';
import { scormPlayerHref } from '@/lib/scorm/routes';
import { ScormSettingsForm } from './scorm-settings-form';

// Las pestañas que no se ven al abrir el panel van en su propio chunk: se descargan al elegirlas.
const ScormPackageTab = lazy(() => import('./scorm-package-tab').then((m) => ({ default: m.ScormPackageTab })));
const ScormResults = lazy(() => import('./scorm-results').then((m) => ({ default: m.ScormResults })));

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;
const loading = <div className="grid gap-4" aria-busy="true"><Skeleton className="h-16" /><Skeleton className="h-16" /></div>;

/** Configurar la actividad desde la fila del editor del curso (un borrador aún no está en el aula). */
export function ScormEditorDialog({ open, onOpenChange, courseId, itemId, title, onCloseAutoFocus }: {
  open: boolean; onOpenChange: (open: boolean) => void; courseId: string; itemId: string; title: string; onCloseAutoFocus?: (e: Event) => void;
}) {
  const t = useTranslations('scorm.panel');
  const tc = useTranslations('common');
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={t('editorTitle', { title })} closeLabel={tc('close')} size="lg" className="max-w-4xl" onCloseAutoFocus={onCloseAutoFocus}>
        <StaffScormPanel courseId={courseId} itemId={itemId} />
      </DialogContent>
    </Dialog>
  );
}

type Tab = 'settings' | 'package' | 'results';

/**
 * La actividad SCORM para el personal: «Vista previa» y las pestañas «Configuración», «Paquete» y «Resultados». `noAccessOnError`: viene de un
 * 403 en `/me` (quien no rinde); si la configuración tampoco se puede leer, no tiene acceso y no se ofrece «Reintentar».
 */
export function StaffScormPanel({ courseId, itemId, noAccessOnError = false }: { courseId: string; itemId: string; noAccessOnError?: boolean }) {
  const t = useTranslations('scorm.panel');
  const tc = useTranslations('common');
  const q = useScormStaff(courseId, itemId);
  const [tab, setTab] = useState<Tab>('settings');
  // Una vez abierta, la pestaña «Paquete» sigue montada (oculta) al cambiar de pestaña: si no, se desmontaría y cancelaría a mitad un
  // «Reemplazar paquete» en curso. Hasta abrirla no se monta (su chunk se descarga al elegirla).
  const [packageOpened, setPackageOpened] = useState(false);
  const previewHelp = useId();
  if (q.isPending) return loading;
  if (!q.data && noAccessOnError) return <Alert tone="info">{t('noAccess')}</Alert>;
  if (!q.data) return <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => void q.refetch()}>{tc('retry')}</Button>}>{t('loadError')}</Alert>;
  const activity = q.data;
  // El personal juega en vista previa, sin guardar nada: solo con un paquete vigente listo y el contenido disponible.
  const canPreview = activity.available && activity.current?.status === 'READY';

  return (
    <div className="grid gap-6">
      {activity.readOnly ? <ReadOnlyNotice /> : null}
      <div className="flex flex-wrap items-center gap-4">
        {activity.status === 'DRAFT' ? <Badge tone="warning" size="sm">{t('draft')}</Badge> : null}
        <span className="text-sm text-fg-muted">{t('attemptsCount', { count: activity.attemptsCount })}</span>
        <div className="ml-auto flex flex-wrap items-center gap-3">
          <span id={previewHelp} className="text-xs text-fg-muted">{canPreview ? t('previewHelp') : t('previewUnavailable')}</span>
          {canPreview
            ? <Link href={scormPlayerHref(courseId, itemId, { preview: true })} variant="button" buttonVariant="secondary" size="sm" aria-describedby={previewHelp}><Eye {...ICON} />{t('preview')}</Link>
            : <Button variant="secondary" size="sm" leading={<Eye {...ICON} />} disabled aria-describedby={previewHelp}>{t('preview')}</Button>}
        </div>
      </div>
      <Tabs value={tab} onValueChange={(v) => { setTab(v as Tab); if (v === 'package') setPackageOpened(true); }}>
        <TabsList aria-label={t('tabsLabel')}>
          <TabsTrigger value="settings">{t('tabs.settings')}</TabsTrigger>
          <TabsTrigger value="package">{t('tabs.package')}</TabsTrigger>
          <TabsTrigger value="results">{t('tabs.results')}</TabsTrigger>
        </TabsList>
        <TabsContent value="settings"><ScormSettingsForm courseId={courseId} activity={activity} /></TabsContent>
        <TabsContent value="package" forceMount={packageOpened || undefined} className="data-[state=inactive]:hidden">
          <Suspense fallback={loading}><ScormPackageTab courseId={courseId} itemId={itemId} /></Suspense>
        </TabsContent>
        <TabsContent value="results"><Suspense fallback={loading}><ScormResults courseId={courseId} activity={activity} /></Suspense></TabsContent>
      </Tabs>
    </div>
  );
}
