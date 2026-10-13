import { useTranslations } from 'next-intl';
import { Breadcrumbs } from '@/components/ui';
import type { CourseDto } from '@/lib/api/types';
import { serverApiOrNull } from '@/lib/auth/server';
import { learnHref } from '@/lib/material/classroom';

/** `label` literal (p. ej. el título de una actividad) o `msg`, la clave completa del mensaje (`courses.tabCommunity`). */
export interface Crumb { label?: string; msg?: string; href?: string }

/** El curso para la ruta de navegación de sus subpáginas (comunidad, temas, actividades). */
export function loadCourse(courseId: string, access: string) {
  return serverApiOrNull<CourseDto>(`/api/tenant/courses/${encodeURIComponent(courseId)}`, access);
}

export const courseHref = (courseId: string) => `/courses/${encodeURIComponent(courseId)}`;
/** Igual que `activityBase` de la vista (módulo de cliente: no se puede llamar desde un componente de servidor). */
export const activityHref = (courseId: string, itemId: string) => `${courseHref(courseId)}/community/activities/${encodeURIComponent(itemId)}`;

/**
 * Migas de una actividad (foro del material). El estudiante llega desde el aula: se le ofrece volver a ella en ese mismo ítem. Quien edita el
 * curso llega desde el editor (la ficha del curso), que ya es la miga anterior.
 */
export function activityTrail(courseId: string, itemId: string, canEdit: boolean, last: Crumb): Crumb[] {
  return canEdit ? [last] : [{ msg: 'courses.crumbClassroom', href: learnHref(courseId, { item: itemId }) }, last];
}

/**
 * Componente síncrono (sirve en servidor y en las pruebas de las páginas). Ruta de navegación común a las páginas que cuelgan de un curso: «Cursos › {curso} › …». La última miga sin `href` es la página actual;
 * con `href` la ruta solo nombra a los antecesores (el título de la página va debajo). Sin curso (no se pudo leer) se omite su miga.
 */
export function CourseBreadcrumbs({ courseId, course, trail }: { courseId: string; course: CourseDto | null; trail: Crumb[] }) {
  const t = useTranslations();
  const tc = useTranslations('common');
  const items = [
    { label: t('nav.courses'), href: '/courses' },
    ...(course ? [{ label: course.shortName, href: courseHref(courseId) }] : []),
    ...trail.map((c) => ({ label: c.label ?? t(c.msg!), href: c.href })),
  ];
  return <div className="mb-6"><Breadcrumbs items={items} ariaLabel={tc('breadcrumbs')} /></div>;
}
