'use client';
import { Plus } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { Alert, Button, EmptyState, Skeleton, SortableList, useToast } from '@/components/ui';
import { materialErrorMessage, scheduleErrorMessage } from '@/lib/material/errors';
import { useCourseMaterial, useMaterialActions } from '@/lib/material/hooks';
import { AddMenu } from './add-menu';
import { QuotaSummary } from './quota-summary';
import { SectionItems } from './section-items';
import { SectionPanel } from './section-panel';
import { useSortLabels } from './sort-labels';

/** Editor en el sitio (spec §6): sin «modo edición»; reordenar arrastrando, con el teclado desde el asa o con los botones Subir/Bajar. */
export function ContentEditor({ courseId }: { courseId: string }) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const { data, isPending, isError, refetch } = useCourseMaterial(courseId, 'editor');
  const actions = useMaterialActions(courseId);
  const labels = useSortLabels();
  const [creating, setCreating] = useState(false);
  const onError = (e: unknown, context?: 'schedule') => toast({ title: (context === 'schedule' ? scheduleErrorMessage : materialErrorMessage)(e, t, te('generic')), tone: 'danger' });

  const addSection = async () => {
    setCreating(true);
    try { await actions.createSection(t('sectionDefaultTitle', { n: (data?.sections.length ?? 0) + 1 })); }
    catch (e) { onError(e); }
    finally { setCreating(false); }
  };

  if (isPending) return <div role="status" aria-label={tc('loading')} aria-busy="true" className="grid gap-5"><Skeleton className="h-16" /><Skeleton className="h-16" /></div>;
  if (!data) {
    return <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => void refetch()}>{tc('retry')}</Button>}>{t('loadError')}</Alert>;
  }
  const canEdit = data.canEdit;
  const add = canEdit ? <Button variant="secondary" onClick={addSection} loading={creating} leading={<Plus aria-hidden strokeWidth={1.75} />}>{t('addSection')}</Button> : undefined;
  if (data.sections.length === 0) {
    return <EmptyState title={canEdit ? t('emptyTitle') : t('emptyStudentTitle')} description={canEdit ? t('emptyBody') : t('emptyStudent')} action={add} />;
  }
  return (
    <div className="grid gap-7">
      {canEdit ? <QuotaSummary courseId={courseId} /> : null}
      {isError ? <Alert tone="warning" action={<Button variant="secondary" size="sm" onClick={() => void refetch()}>{tc('retry')}</Button>}>{t('refreshError')}</Alert> : null}
      <SortableList listId="sections" group="sections" items={data.sections} getTitle={(s) => s.title} labels={labels} disabled={!canEdit}
        ariaLabel={t('sectionsLabel')} className="gap-6"
        onMove={(id, list, to) => { if (list === 'sections' && data.sections.some((s) => s.id === id)) actions.moveSection(id, to).catch(onError); }}
        renderItem={(section, handle, moveButtons) => (
          <SectionPanel section={section} handle={handle} moveButtons={moveButtons} actions={actions} onError={onError} readOnly={!canEdit}
            headerExtra={canEdit ? <AddMenu courseId={courseId} section={section} actions={actions} /> : undefined}>
            <SectionItems courseId={courseId} section={section} sections={data.sections} actions={actions} onError={onError} readOnly={!canEdit} />
          </SectionPanel>
        )} />
      {add ? <div>{add}</div> : null}
    </div>
  );
}
