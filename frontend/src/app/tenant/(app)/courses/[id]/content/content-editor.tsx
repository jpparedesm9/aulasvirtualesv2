'use client';
import { Plus } from 'lucide-react';
import { useSearchParams } from 'next/navigation';
import { useTranslations } from 'next-intl';
import { useEffect, useRef, useState, type ReactNode } from 'react';
import { Alert, Button, EmptyState, Skeleton, SortableList, useToast } from '@/components/ui';
import { useCalendarRange } from '@/lib/calendar/hooks';
import { isoToZonedLocal } from '@/lib/calendar/zoned';
import { materialErrorMessage, scheduleErrorMessage } from '@/lib/material/errors';
import { VideoPostersProvider } from '@/lib/material/posters';
import { useCollapsedSections } from '@/lib/material/collapsed-sections';
import { useCourseMaterial, useMaterialActions } from '@/lib/material/hooks';
import { AHEAD_DAYS, PAST_DAYS, addDays, startOfDay } from '../calendar/format';
import { AddMenu } from './add-menu';
import { BlockList } from './block-list';
import { SectionFoldProvider } from './section-fold-context';
import { QuotaSummary } from './quota-summary';
import { SectionPanel } from './section-panel';
import { useSortLabels } from './sort-labels';

export interface ContentEditorProps {
  courseId: string;
  /** Zona del usuario: fecha y hora de las clases síncronas de cada unidad. */
  timezone: string;
  trailing?: ReactNode;
}

/**
 * Editor en el sitio (spec §6): sin «modo edición»; reordenar arrastrando, con el teclado desde el asa o con los botones Subir/Bajar.
 * Cada unidad agrupa sus ítems por apartado; `?unit={id}` despliega esa unidad y la lleva a la vista una vez.
 */
export function ContentEditor(props: ContentEditorProps) {
  // El proveedor vive en una raíz estable (si envolviera solo el retorno final, el cambio de rama remontaría el interruptor de la barra).
  const { data } = useCourseMaterial(props.courseId, 'editor');
  return <VideoPostersProvider courseId={props.courseId} material={data}><EditorBody {...props} /></VideoPostersProvider>;
}

function EditorBody({ courseId, timezone, trailing }: ContentEditorProps) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const { data, isPending, isError, refetch } = useCourseMaterial(courseId, 'editor');
  const actions = useMaterialActions(courseId);
  const fold = useCollapsedSections(courseId, data?.sections.map((s) => s.id) ?? []);
  const labels = useSortLabels();
  const [creating, setCreating] = useState(false);
  // Mismo rango que la agenda del calendario con «pasadas» (spec §11.4): la clase ya dada se ve junto a su grabación.
  const [today] = useState(() => isoToZonedLocal(new Date().toISOString(), timezone).slice(0, 10));
  const { data: calendar } = useCalendarRange(startOfDay(addDays(today, -PAST_DAYS), timezone), startOfDay(addDays(today, AHEAD_DAYS), timezone), courseId);
  const events = calendar?.events ?? [];
  const meetingsEnabled = calendar?.meetingsEnabled ?? false;
  // `?unit=`: se despliega y se desplaza una sola vez, cuando la unidad ya está en la lista (plegarla después la deja plegada).
  const unit = useSearchParams().get('unit');
  const revealedUnit = useRef(false);
  const openSection = fold.open;
  useEffect(() => {
    if (revealedUnit.current || !unit || !data?.sections.some((s) => s.id === unit)) return;
    revealedUnit.current = true;
    openSection(unit);
    document.getElementById(`unit-${unit}`)?.scrollIntoView({ block: 'start' });
  }, [unit, data, openSection]);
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
            headerExtra={canEdit ? <AddMenu courseId={courseId} section={section} block="RESOURCES" actions={actions} /> : undefined}>
            <BlockList courseId={courseId} section={section} sections={data.sections} actions={actions} onError={onError} readOnly={!canEdit}
              timezone={timezone} events={events} meetingsEnabled={meetingsEnabled} />
          </SectionPanel>
        )} />
      </SectionFoldProvider>
      {add ? <div>{add}</div> : null}
    </div>
  );
}
