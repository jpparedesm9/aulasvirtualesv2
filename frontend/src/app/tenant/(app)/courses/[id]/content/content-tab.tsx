'use client';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { Switch } from '@/components/ui';
import { LazyContentEditor, LazyMaterialViewer } from './lazy';

/** Quien edita trabaja en el sitio y puede previsualizar lo que ve un estudiante; el resto ve el visor. */
export function ContentTab({ courseId, canEdit }: { courseId: string; canEdit: boolean }) {
  const t = useTranslations('material');
  const tc = useTranslations('courses');
  const [preview, setPreview] = useState(false);
  // h1 (ficha) > h2 (pestaña) > h3 (secciones y título del ítem): sin saltos de nivel.
  const heading = <h2 className="sr-only">{tc('tabContent')}</h2>;
  if (!canEdit) return <div className="grid gap-5">{heading}<LazyMaterialViewer courseId={courseId} /></div>;
  return (
    <div className="grid gap-7">
      {heading}
      <div className="flex justify-end">
        <Switch id="material-preview" checked={preview} onCheckedChange={setPreview} label={t('previewAsStudent')} />
      </div>
      {preview ? <LazyMaterialViewer courseId={courseId} /> : <LazyContentEditor courseId={courseId} />}
    </div>
  );
}
