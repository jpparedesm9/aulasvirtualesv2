'use client';
import { useSearchParams } from 'next/navigation';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { Switch } from '@/components/ui';
import { useCourseMaterial } from '@/lib/material/hooks';
import { LazyContentEditor, LazyMaterialViewer } from './lazy';

/** Quien edita trabaja en el sitio y puede previsualizar lo que ve un estudiante; el resto ve el visor. */
export function ContentTab({ courseId, canEdit }: { courseId: string; canEdit: boolean }) {
  const t = useTranslations('material');
  const tc = useTranslations('courses');
  // Enlace al minuto (`?item=`): quien edita lo ve en la vista de estudiante si el ítem existe en ella; un ítem desconocido deja el editor como siempre.
  const linkedItem = useSearchParams().get('item');
  const { data: student } = useCourseMaterial(courseId, 'student', canEdit && !!linkedItem);
  const linkValid = !!linkedItem && !!student?.sections.some((sec) => sec.items.some((i) => i.id === linkedItem));
  const [previewChoice, setPreviewChoice] = useState<boolean | null>(null);
  const preview = previewChoice ?? linkValid;
  // h1 (ficha) > h2 (pestaña) > h3 (secciones y título del ítem): sin saltos de nivel.
  const heading = <h2 className="sr-only">{tc('tabContent')}</h2>;
  if (!canEdit) return <div className="grid gap-5">{heading}<LazyMaterialViewer courseId={courseId} /></div>;
  return (
    <div className="grid gap-7">
      {heading}
      <div className="flex justify-end">
        <Switch id="material-preview" checked={preview} onCheckedChange={setPreviewChoice} label={t('previewAsStudent')} />
      </div>
      {preview ? <LazyMaterialViewer courseId={courseId} /> : <LazyContentEditor courseId={courseId} />}
    </div>
  );
}
