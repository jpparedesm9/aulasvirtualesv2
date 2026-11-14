'use client';
import dynamic from 'next/dynamic';
import { type ComponentProps, Suspense, lazy } from 'react';
import { DialogLoading } from '@/components/ui/dialog-loading';
import { Skeleton } from '@/components/ui/skeleton';

/*
 * Los diálogos de «Agregar» se descargan al abrirlos por primera vez. Van con `React.lazy` y no con `next/dynamic`: no se montan al cargar
 * el editor (solo al elegir su opción del menú), así que según la REGLA de `scripts/check-bundle.mjs` quedan fuera del presupuesto de la
 * ficha del curso; con `next/dynamic` el script contaba sus chunks (subida, cuota, editor Markdown del foro, formulario de la tarea).
 */
const AddFileDialog = lazy(() => import('./add-file-dialog').then((m) => ({ default: m.AddFileDialog })));
const AddLinkDialog = lazy(() => import('./add-link-dialog').then((m) => ({ default: m.AddLinkDialog })));
const AddForumDialog = lazy(() => import('./add-forum-dialog').then((m) => ({ default: m.AddForumDialog })));
const AddAssignmentDialog = lazy(() => import('./add-assignment-dialog').then((m) => ({ default: m.AddAssignmentDialog })));
const AddQuizDialog = lazy(() => import('./add-quiz-dialog').then((m) => ({ default: m.AddQuizDialog })));
const AddScormDialog = lazy(() => import('./add-scorm-dialog').then((m) => ({ default: m.AddScormDialog })));
// La configuración del cuestionario desde el editor (sus tres pestañas): solo al pulsar «Configurar» en su fila.
const QuizEditorDialog = lazy(() => import('./quiz-staff-panel').then((m) => ({ default: m.QuizEditorDialog })));

export function LazyAddFileDialog(props: ComponentProps<typeof AddFileDialog>) {
  return <Suspense fallback={<DialogLoading />}><AddFileDialog {...props} /></Suspense>;
}
export function LazyAddLinkDialog(props: ComponentProps<typeof AddLinkDialog>) {
  return <Suspense fallback={<DialogLoading />}><AddLinkDialog {...props} /></Suspense>;
}
export function LazyAddForumDialog(props: ComponentProps<typeof AddForumDialog>) {
  return <Suspense fallback={<DialogLoading />}><AddForumDialog {...props} /></Suspense>;
}
export function LazyAddAssignmentDialog(props: ComponentProps<typeof AddAssignmentDialog>) {
  return <Suspense fallback={<DialogLoading />}><AddAssignmentDialog {...props} /></Suspense>;
}
export function LazyAddQuizDialog(props: ComponentProps<typeof AddQuizDialog>) {
  return <Suspense fallback={<DialogLoading />}><AddQuizDialog {...props} /></Suspense>;
}
export function LazyQuizEditorDialog(props: ComponentProps<typeof QuizEditorDialog>) {
  return <Suspense fallback={<DialogLoading />}><QuizEditorDialog {...props} /></Suspense>;
}
// La configuración de la actividad SCORM desde el editor (sus tres pestañas): solo al pulsar «Configurar» en su fila.
const ScormEditorDialog = lazy(() => import('./scorm-staff-panel').then((m) => ({ default: m.ScormEditorDialog })));
export function LazyAddScormDialog(props: ComponentProps<typeof AddScormDialog>) {
  return <Suspense fallback={<DialogLoading />}><AddScormDialog {...props} /></Suspense>;
}
export function LazyScormEditorDialog(props: ComponentProps<typeof ScormEditorDialog>) {
  return <Suspense fallback={<DialogLoading />}><ScormEditorDialog {...props} /></Suspense>;
}

const loading = () => <div className="grid gap-5" aria-hidden><Skeleton className="h-16" /><Skeleton className="h-16" /></div>;

/** El editor en su propio chunk: la ficha del curso no lo descarga hasta abrirlo (presupuesto de bundle). */
export const LazyContentEditor = dynamic(() => import('./content-editor').then((m) => m.ContentEditor), { loading });
