'use client';
import { useSearchParams } from 'next/navigation';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { Skeleton, Switch } from '@/components/ui';
import { useCourseMaterial } from '@/lib/material/hooks';
import { LazyContentEditor, LazyMaterialViewer } from './lazy';

/** Quien edita trabaja en el sitio y puede previsualizar lo que ve un estudiante; el resto ve el visor. */
export function ContentTab({ courseId, canEdit }: { courseId: string; canEdit: boolean }) {
  const t = useTranslations('material');
  const tc = useTranslations('courses');
  const tCommon = useTranslations('common');
  // Enlace al minuto (`?item=`): quien edita lo ve en la vista de estudiante si el ítem existe en ella; un ítem desconocido deja el editor como siempre.
  const linkedItem = useSearchParams().get('item');
  const { data: student, isError } = useCourseMaterial(courseId, 'student', canEdit && !!linkedItem);
  const linkValid = !!linkedItem && !!student?.sections.some((sec) => sec.items.some((i) => i.id === linkedItem));
  // La elección manual vale solo para el enlace con el que se hizo: otro enlace (otro ítem) vuelve a llevar a la vista previa.
  const [choice, setChoice] = useState<{ item: string | null; preview: boolean } | null>(null);
  const previewChoice = choice && choice.item === linkedItem ? choice.preview : null;
  const preview = previewChoice ?? linkValid;
  // Con un enlace sin resolver (y sin haber elegido) no se monta el editor para desmontarlo enseguida: esqueleto hasta saber si el ítem existe (error ⇒ editor).
  const resolving = canEdit && !!linkedItem && previewChoice === null && student === undefined && !isError;
  // h1 (ficha) > h2 (pestaña) > h3 (secciones y título del ítem): sin saltos de nivel.
  const heading = <h2 className="sr-only">{tc('tabContent')}</h2>;
  if (!canEdit) return <div className="grid gap-5">{heading}<LazyMaterialViewer courseId={courseId} /></div>;
  return (
    <div className="grid gap-7">
      {heading}
      <div className="flex justify-end">
        <Switch id="material-preview" checked={preview} onCheckedChange={(on) => setChoice({ item: linkedItem, preview: on })} label={t('previewAsStudent')} />
      </div>
      {resolving
        ? <div role="status" aria-label={tCommon('loading')} aria-busy="true" className="grid gap-5"><Skeleton className="h-16" /><Skeleton className="h-16" /></div>
        : preview ? <LazyMaterialViewer courseId={courseId} /> : <LazyContentEditor courseId={courseId} />}
    </div>
  );
}
