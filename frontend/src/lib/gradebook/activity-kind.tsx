import { FileText, ListChecks, Package } from 'lucide-react';
import { learnHref } from '@/lib/material/classroom';
import type { ActivityKind } from './types';

/**
 * Lo que cambia según el tipo de una actividad del calificador (tarea, cuestionario o paquete SCORM), en un solo sitio: su rótulo
 * (`gradebook.task|quiz|scorm`), su icono y adónde lleva. La tarea se califica en sus entregas; el cuestionario y el paquete SCORM, en su
 * ítem del aula (donde está su panel de resultados). Un tipo nulo o desconocido (respuesta de un backend anterior) se trata como tarea.
 */
const KINDS: Record<ActivityKind, { label: 'task' | 'quiz' | 'scorm'; inClassroom: boolean }> = {
  ASSIGNMENT: { label: 'task', inClassroom: false },
  QUIZ: { label: 'quiz', inClassroom: true },
  SCORM: { label: 'scorm', inClassroom: true },
};

const of = (kind: ActivityKind | null | undefined) => (kind ? KINDS[kind] : undefined) ?? KINDS.ASSIGNMENT;

/** La clave de `gradebook` con el nombre del tipo («Tarea», «Cuestionario», «Paquete SCORM»). */
export const activityLabelKey = (kind: ActivityKind | null | undefined) => of(kind).label;

/** El icono del tipo (decorativo: el tipo se dice también en texto). */
export function ActivityKindIcon({ kind, className }: { kind: ActivityKind | null | undefined; className?: string }) {
  const props = { className, 'aria-hidden': true, strokeWidth: 1.75 } as const;
  switch (kind) {
    case 'QUIZ': return <ListChecks {...props} />;
    case 'SCORM': return <Package {...props} />;
    default: return <FileText {...props} />;
  }
}

/** El enlace de la actividad: la tarea, a sus entregas; el cuestionario y el paquete SCORM, a su ítem del aula. */
export function activityHref(courseId: string, kind: ActivityKind | null | undefined, itemId: string): string {
  return of(kind).inClassroom ? learnHref(courseId, { item: itemId })
    : `/courses/${encodeURIComponent(courseId)}/assignments/${encodeURIComponent(itemId)}`;
}
