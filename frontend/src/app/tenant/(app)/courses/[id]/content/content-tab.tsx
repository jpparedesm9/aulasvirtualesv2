'use client';
import { useRouter, useSearchParams } from 'next/navigation';
import { useTranslations } from 'next-intl';
import { useEffect, useState } from 'react';
import { Skeleton, Switch } from '@/components/ui';
import { learnHref } from '@/lib/material/classroom';
import { useCourseMaterial } from '@/lib/material/hooks';
import { LazyContentEditor, LazyCourseHome } from './lazy';

/** Quien edita trabaja en el sitio y puede previsualizar la portada del estudiante; el resto ve la portada (cada ítem abre el aula). */
export function ContentTab({ courseId, canEdit }: { courseId: string; canEdit: boolean }) {
  const t = useTranslations('material');
  const tc = useTranslations('courses');
  const tCommon = useTranslations('common');
  const router = useRouter();
  const params = useSearchParams();
  // Enlace al minuto (`?item=&t=`): quien edita pasa al aula en vista previa si el ítem existe en la vista de estudiante; un ítem desconocido deja el editor como siempre.
  const linkedItem = params.get('item');
  const linkedTime = params.get('t');
  const { data: student, isError } = useCourseMaterial(courseId, 'student', canEdit && !!linkedItem);
  const linkValid = !!linkedItem && !!student?.sections.some((sec) => sec.items.some((i) => i.id === linkedItem));
  const [preview, setPreview] = useState(false);
  useEffect(() => {
    if (canEdit && linkValid) router.replace(learnHref(courseId, { item: linkedItem, t: linkedTime, preview: true }));
  }, [canEdit, linkValid, router, courseId, linkedItem, linkedTime]);
  // Con un enlace sin resolver (o ya resuelto y en camino al aula) no se monta el editor para desmontarlo enseguida: esqueleto (error ⇒ editor).
  const resolving = canEdit && !!linkedItem && (linkValid || (student === undefined && !isError));
  // h1 (ficha) > h2 (pestaña) > h3 (secciones): sin saltos de nivel.
  const heading = <h2 className="sr-only">{tc('tabContent')}</h2>;
  if (!canEdit) return <div className="grid gap-5">{heading}<LazyCourseHome courseId={courseId} /></div>;
  // El interruptor vive en la barra del editor (una sola instancia); en vista previa o mientras se resuelve el enlace, en su propia fila.
  const previewSwitch = <Switch id="material-preview" checked={preview} onCheckedChange={setPreview} label={t('previewAsStudent')} />;
  const switchRow = <div className="flex justify-end">{previewSwitch}</div>;
  return (
    <div className="grid gap-5">
      {heading}
      {resolving ? (
        <>
          {switchRow}
          <div role="status" aria-label={tCommon('loading')} aria-busy="true" className="grid gap-5"><Skeleton className="h-16" /><Skeleton className="h-16" /></div>
        </>
      ) : preview ? (
        <>
          {switchRow}
          <LazyCourseHome courseId={courseId} preview />
        </>
      ) : <LazyContentEditor courseId={courseId} trailing={previewSwitch} />}
    </div>
  );
}
