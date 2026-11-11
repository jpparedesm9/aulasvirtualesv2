'use client';
import { useRouter, useSearchParams } from 'next/navigation';
import { useTranslations } from 'next-intl';
import { useEffect, useRef, useState } from 'react';
import { Button, Skeleton, Switch } from '@/components/ui';
import { learnHref } from '@/lib/material/classroom';
import { useCourseMaterial } from '@/lib/material/hooks';
import { LazyUnitsGrid } from '../units/lazy';
import { LazyContentEditor } from './lazy';

/**
 * Pestaña Unidades. El estudiante ve la rejilla de unidades; quien edita ve la misma rejilla (vista de editor) con «Editar contenido»,
 * que abre el editor y lo recuerda en la dirección (`?edit=1`), donde puede previsualizar la rejilla del estudiante.
 */
export function ContentTab({ courseId, canEdit, viewAsEditor = canEdit, timezone }: { courseId: string; canEdit: boolean; /** Ve el curso como editor aunque no pueda editarlo (periodo cerrado): rejilla de editor, sin «Editar contenido». */ viewAsEditor?: boolean; /** Zona del usuario (fechas de la rejilla). */ timezone: string }) {
  const t = useTranslations('material');
  const tc = useTranslations('courses');
  const tCommon = useTranslations('common');
  const tu = useTranslations('units');
  const router = useRouter();
  const params = useSearchParams();
  // Enlace al minuto (`?item=&t=`): quien edita pasa al aula en vista previa si el ítem existe en la vista de estudiante; un ítem desconocido deja la rejilla o el editor como siempre.
  const linkedItem = params.get('item');
  const linkedTime = params.get('t');
  const { data: student, isError } = useCourseMaterial(courseId, 'student', canEdit && !!linkedItem);
  const linkValid = !!linkedItem && !!student?.sections.some((sec) => sec.items.some((i) => i.id === linkedItem));
  const [preview, setPreview] = useState(false);
  const [editing, setEditing] = useState(() => params.get('edit') === '1');
  // Sin entrada nueva en el historial: «atrás» desde un foro o una tarea vuelve al editor.
  const setEditMode = (on: boolean) => {
    setEditing(on);
    if (!on) setPreview(false);
    const url = new URL(window.location.href);
    if (on) url.searchParams.set('edit', '1'); else url.searchParams.delete('edit');
    window.history.replaceState(window.history.state, '', url);
  };
  useEffect(() => {
    if (canEdit && linkValid) router.replace(learnHref(courseId, { item: linkedItem, t: linkedTime, preview: true }));
  }, [canEdit, linkValid, router, courseId, linkedItem, linkedTime]);
  // El interruptor cambia de subárbol al alternar (barra del editor ↔ fila propia): React lo remonta y el foco caería al <body>.
  // Tras cada cambio de `preview` (no al montar) se devuelve a `#material-preview`; si aún no existe (editor perezoso cargando), se reintenta unos fotogramas.
  const shownPreview = useRef(preview);
  useEffect(() => {
    if (shownPreview.current === preview) return;
    shownPreview.current = preview;
    let frame = 0;
    let tries = 0;
    const focusSwitch = () => {
      const el = document.getElementById('material-preview');
      if (el) { el.focus(); return; }
      if (++tries < 120) frame = requestAnimationFrame(focusSwitch);
    };
    focusSwitch();
    return () => cancelAnimationFrame(frame);
  }, [preview]);
  // Con un enlace sin resolver (o ya resuelto y en camino al aula) no se monta nada para desmontarlo enseguida: esqueleto (error ⇒ rejilla o editor, como sin enlace).
  const resolving = canEdit && !!linkedItem && (linkValid || (student === undefined && !isError));
  // Sin `onEdit` la rejilla no ofrece «Editar contenido»; su `canEdit` solo abre el aula en vista previa desde la búsqueda.
  if (!canEdit) return <LazyUnitsGrid courseId={courseId} view={viewAsEditor ? 'editor' : 'student'} timezone={timezone} canEdit={viewAsEditor} />;
  if (!resolving && !editing) return <LazyUnitsGrid courseId={courseId} view="editor" timezone={timezone} canEdit onEdit={() => setEditMode(true)} />;
  // El interruptor vive en la barra del editor (una sola instancia); en vista previa o mientras se resuelve el enlace, en su propia fila.
  const previewSwitch = <Switch id="material-preview" checked={preview} onCheckedChange={setPreview} label={t('previewAsStudent')} />;
  const switchRow = <div className="flex justify-end">{previewSwitch}</div>;
  // h1 (ficha) > h2 (pestaña) > h3 (secciones): sin saltos de nivel. La rejilla (vista previa) trae su propio h2.
  const heading = <h2 className="sr-only">{tc('tabContent')}</h2>;
  return (
    <div className="grid gap-5">
      {resolving ? (
        <>
          {heading}
          {editing ? switchRow : null}
          <div role="status" aria-label={tCommon('loading')} aria-busy="true" className="grid gap-5"><Skeleton className="h-16" /><Skeleton className="h-16" /></div>
        </>
      ) : preview ? (
        <>
          {switchRow}
          <LazyUnitsGrid courseId={courseId} view="student" timezone={timezone} canEdit preview />
        </>
      ) : (
        <>
          {heading}
          <LazyContentEditor courseId={courseId} timezone={timezone} trailing={<>{previewSwitch}<Button variant="ghost" onClick={() => setEditMode(false)}>{tu('viewUnits')}</Button></>} />
        </>
      )}
    </div>
  );
}
