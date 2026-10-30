'use client';
import { Plus } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useState, type ReactNode } from 'react';
import { Alert, Button, EmptyState, Skeleton, SortableList, useToast } from '@/components/ui';
import { materialErrorMessage, scheduleErrorMessage } from '@/lib/material/errors';
import { VideoPostersProvider } from '@/lib/material/posters';
import { useCollapsedSections } from '@/lib/material/collapsed-sections';
import { useCourseMaterial, useMaterialActions } from '@/lib/material/hooks';
import { AddMenu } from './add-menu';
import { SectionFoldProvider } from './section-fold-context';
import { QuotaSummary } from './quota-summary';
import { SectionItems } from './section-items';
import { SectionPanel } from './section-panel';
import { useSortLabels } from './sort-labels';

/** Editor en el sitio (spec §6): sin «modo edición»; reordenar arrastrando, con el teclado desde el asa o con los botones Subir/Bajar. */
export function ContentEditor(props: { courseId: string; trailing?: ReactNode }) {
  // El proveedor vive en una raíz estable (si envolviera solo el retorno final, el cambio de rama remontaría el interruptor de la barra).
  const { data } = useCourseMaterial(props.courseId, 'editor');
  return <VideoPostersProvider courseId={props.courseId} material={data}><EditorBody {...props} /></VideoPostersProvider>;
}

function EditorBody({ courseId, trailing }: { courseId: string; trailing?: ReactNode }) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const { data, isPending, isError, refetch } = useCourseMaterial(courseId, 'editor');
  const actions = useMaterialActions(courseId);
  const fold = useCollapsedSections(courseId, data?.sections.map((s) => s.id) ?? []);
  const labels = useSortLabels();
  const [creating, setCreating] = useState(false);
  const onError = (e: unknown, context?: 'schedule') => toast({ title: (context === 'schedule' ? scheduleErrorMessage : materialErrorMessage)(e, t, te('generic')), tone: 'danger' });

  const addSection = async () => {
    setCreating(true);
    try { await actions.createSection(t('sectionDefaultTitle', { n: (data?.sections.length ?? 0) + 1 })); }
    catch (e) { onError(e); }
    finally { setCreating(false); }
  };

  const bar = (left?: ReactNode) => (!left && !trailing ? null : (
    <div className="flex flex-wrap items-center justify-between gap-3">
      <div className="flex min-w-0 flex-wrap items-center gap-3">{left}</div>
      {trailing ? <div className="flex items-center gap-3">{trailing}</div> : null}
    </div>
  ));

  if (isPending) {
    return (
      <div className="grid gap-5">
        {bar()}
        <div role="status" aria-label={tc('loading')} aria-busy="true" className="grid gap-5"><Skeleton className="h-16" /><Skeleton className="h-16" /></div>
      </div>
    );
  }
  if (!data) {
    return (
      <div className="grid gap-5">
        {bar()}
        <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => void refetch()}>{tc('retry')}</Button>}>{t('loadError')}</Alert>
      </div>
    );
  }
  const canEdit = data.canEdit;
  const add = canEdit ? <Button variant="secondary" onClick={addSection} loading={creating} leading={<Plus aria-hidden strokeWidth={1.75} />}>{t('addSection')}</Button> : undefined;
  if (data.sections.length === 0) {
    return (
      <div className="grid gap-5">
        {bar()}
        <EmptyState title={canEdit ? t('emptyTitle') : t('emptyStudentTitle')} description={canEdit ? t('emptyBody') : t('emptyStudent')} action={add} />
      </div>
    );
  }
  return (
    <div className="grid gap-4">
      {bar(
        <>
          <span className="text-sm text-fg-muted">{t('editorSummary', { sections: data.sections.length, items: data.sections.reduce((n, s) => n + s.items.length, 0) })}</span>
          <Button variant="ghost" size="sm" onClick={() => fold.setAll(!fold.allOpen)}>{fold.allOpen ? t('collapseAll') : t('expandAll')}</Button>
        </>,
      )}
      {canEdit ? <QuotaSummary courseId={courseId} /> : null}
      {isError ? <Alert tone="warning" action={<Button variant="secondary" size="sm" onClick={() => void refetch()}>{tc('retry')}</Button>}>{t('refreshError')}</Alert> : null}
      <SectionFoldProvider value={fold.open}>
      <SortableList listId="sections" group="sections" items={data.sections} getTitle={(s) => s.title} labels={labels} disabled={!canEdit}
        ariaLabel={t('sectionsLabel')} className="gap-3"
        onMove={(id, list, to) => { if (list === 'sections' && data.sections.some((s) => s.id === id)) actions.moveSection(id, to).catch(onError); }}
        renderItem={(section, handle, moveButtons) => (
          <SectionPanel section={section} handle={handle} moveButtons={moveButtons} actions={actions} onError={onError} readOnly={!canEdit}
            open={fold.isOpen(section.id)} onOpenChange={() => fold.toggle(section.id)}
            headerExtra={canEdit ? <AddMenu courseId={courseId} section={section} actions={actions} /> : undefined}>
            <SectionItems courseId={courseId} section={section} sections={data.sections} actions={actions} onError={onError} readOnly={!canEdit} />
          </SectionPanel>
        )} />
      </SectionFoldProvider>
      {add ? <div>{add}</div> : null}
    </div>
  );
}
