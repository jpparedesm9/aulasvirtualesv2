import type { MaterialSectionDto } from '@/lib/api/types';
import type { CalendarPage } from '@/lib/calendar/types';
import { isLockedSection } from '@/lib/material/blocks';
import type { CourseProgress } from '@/lib/progress/types';

/** Estado de una unidad en la rejilla; `untracked` = sin seguimiento de progreso (docente sin matrícula): ni barra ni estado. */
export type UnitState = 'done' | 'inProgress' | 'available' | 'locked' | 'untracked';

/** Estado y porcentaje de una unidad. El marcador programado siempre es `locked`; sin seguimiento no hay porcentaje. */
export function unitState(section: MaterialSectionDto, progress: CourseProgress | undefined): { state: UnitState; percent: number | null } {
  if (isLockedSection(section)) return { state: 'locked', percent: null };
  if (!progress?.tracked) return { state: 'untracked', percent: null };
  const percent = progress.sections.find((s) => s.sectionId === section.id)?.counts.percent ?? 0;
  if (percent >= 100) return { state: 'done', percent: 100 };
  return { state: percent > 0 ? 'inProgress' : 'available', percent };
}

type Translate = (key: string, values?: Record<string, string | number>) => string;

/**
 * La única línea de contexto de la tarjeta, la primera que exista: próxima clase de la unidad → próxima entrega de un ítem
 * de la unidad → «n recursos · m actividades» (actividades = todo lo que no es recurso). Sin ítems ni nada próximo: `null`.
 * `t` = `useTranslations('units')`; las fechas se pintan en la zona del usuario.
 */
export function unitContext(section: MaterialSectionDto, page: CalendarPage | undefined, opts: { now: number; timezone: string; locale: string; t: Translate }): string | null {
  const { now, timezone, locale, t } = opts;
  // `until` decide si aún cuenta; `at`, el orden. Una clase cuenta hasta que termina (la que está en curso sigue siendo «la próxima»,
  // como en la vista de la unidad); una entrega, hasta su fecha.
  const upcoming = <T,>(xs: readonly T[], at: (x: T) => string, until: (x: T) => string = at) =>
    xs.filter((x) => Date.parse(until(x)) >= now).sort((a, b) => Date.parse(at(a)) - Date.parse(at(b)))[0];

  const nextClass = upcoming((page?.events ?? []).filter((e) => e.section?.id === section.id), (e) => e.startsAt, (e) => e.endsAt);
  if (nextClass) {
    const date = new Intl.DateTimeFormat(locale, { timeZone: timezone, weekday: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit' }).format(new Date(nextClass.startsAt));
    return t('nextClass', { date });
  }
  const ids = new Set(section.items.map((i) => i.id));
  const nextDue = upcoming((page?.deadlines ?? []).filter((d) => ids.has(d.itemId)), (d) => d.at);
  if (nextDue) {
    const date = new Intl.DateTimeFormat(locale, { timeZone: timezone, day: 'numeric', month: 'short' }).format(new Date(nextDue.at));
    return t('nextDue', { date });
  }
  if (section.items.length === 0) return null;
  const resources = section.items.filter((i) => i.block === 'RESOURCES').length;
  return t('counts', { resources, activities: section.items.length - resources });
}
