'use client';
import { Check, CircleDot, Lock } from 'lucide-react';
import { AppLink } from '@/components/ui/app-link';
import { useLocale, useTranslations } from 'next-intl';
import type { MaterialSectionDto } from '@/lib/api/types';
import { COVER_CLASSES, coverForUnit } from '@/lib/courses/cover';
import { unitTitle } from '@/lib/material/blocks';
import { unitHref } from '@/lib/material/classroom';
import { LinkPendingReporter } from '@/lib/nav/link-pending';
import { isPlainClick } from '@/lib/nav/plain-click';
import type { CourseProgress } from '@/lib/progress/types';
import { cn } from '@/lib/utils/cn';
import { unitState, type UnitState } from '../unit-state';

export interface UnitsRailProps {
  courseId: string;
  sections: readonly MaterialSectionDto[];
  /** `undefined` (o sin seguimiento): sin estado de avance; los marcadores programados siguen bloqueados. */
  progress: CourseProgress | undefined;
  currentId: string;
  /** `editor`: todas las unidades son enlace (también borradores y programadas) y no hay estado de avance. */
  view: 'student' | 'editor';
  /** Vista previa del editor: los enlaces conservan `?preview=1`. */
  preview?: boolean;
  /** Zona del usuario para la fecha de apertura de las bloqueadas. */
  timezone: string;
  /**
   * Cambia de unidad sin pedirla al servidor (el material ya está en el cliente). Un clic normal lo llama; Ctrl/⌘/Mayús/clic central siguen
   * abriendo el enlace de siempre en otra pestaña. Sin esta función cada unidad es un enlace de navegación corriente.
   */
  onSelect?: (sectionId: string) => void;
}

const ICON = { 'aria-hidden': true, strokeWidth: 2, className: 'size-icon-sm shrink-0' } as const;
const STATE_ICON: Partial<Record<UnitState, React.ReactNode>> = {
  done: <Check {...ICON} className={cn(ICON.className, 'text-status-success-fg')} />,
  inProgress: <CircleDot {...ICON} className={cn(ICON.className, 'text-fg-link')} />,
  locked: <Lock {...ICON} className={cn(ICON.className, 'text-fg-muted')} />,
};

/**
 * Lista de las unidades del curso junto a la unidad abierta: punto de color, título y estado (icono + texto oculto, nunca solo color).
 * La actual lleva `aria-current="page"`; la bloqueada no es enlace y dice cuándo se abre en `title`. Por debajo de `lg` es una tira
 * horizontal de chips desplazable (la piel de los chips del muro).
 */
export function UnitsRail({ courseId, sections, progress, currentId, view, preview = false, timezone, onSelect }: UnitsRailProps) {
  const t = useTranslations('units');
  const locale = useLocale();
  const openDate = new Intl.DateTimeFormat(locale, { timeZone: timezone, day: 'numeric', month: 'short' });
  return (
    <nav aria-label={t('unitsLabel')} className="min-w-0">
      <p aria-hidden className="mb-3 hidden px-3 text-2xs font-semibold uppercase tracking-wide text-fg-muted lg:block">{t('unitsLabel')}</p>
      <ul role="list" className="-mx-1 flex gap-2 overflow-x-auto px-1 py-1 [scrollbar-width:none] lg:mx-0 lg:grid lg:gap-1 lg:overflow-visible lg:p-0 [&::-webkit-scrollbar]:hidden">
        {sections.map((s) => {
          const state: UnitState = view === 'editor' ? 'untracked' : unitState(s, progress).state;
          const current = s.id === currentId;
          const locked = state === 'locked';
          const stateText = state === 'untracked' ? null : t(`state.${state}`);
          const body = (
            <>
              <span aria-hidden className={cn('size-2.5 shrink-0 rounded-full bg-gradient-to-br', COVER_CLASSES[coverForUnit(s.position)], locked && 'opacity-40 grayscale')} />
              <span className="min-w-0 flex-1 truncate">{unitTitle(s, t).heading}</span>
              {STATE_ICON[state] ?? null}
              {stateText ? <span className="sr-only">{`, ${stateText}`}</span> : null}
            </>
          );
          const skin = cn('inline-flex min-h-control-sm shrink-0 items-center gap-2 whitespace-nowrap rounded-full border px-4 text-sm font-medium transition-colors duration-150',
            'lg:flex lg:h-auto lg:min-h-0 lg:w-full lg:rounded-lg lg:border-0 lg:px-3 lg:py-2');
          return (
            <li key={s.id} className="flex shrink-0 lg:block">
              {locked ? (
                <span title={s.publishAt ? t('opensOn', { date: openDate.format(new Date(s.publishAt)) }) : undefined}
                  className={cn(skin, 'cursor-default border-border-subtle bg-bg-sunken text-fg-muted lg:bg-transparent')}>{body}</span>
              ) : (
                <AppLink href={unitHref(courseId, s.id, { preview })} aria-current={current ? 'page' : undefined} prefetch={onSelect ? false : undefined}
                  onClick={onSelect ? (e) => { if (isPlainClick(e)) { e.preventDefault(); onSelect(s.id); } } : undefined}
                  className={cn(skin, 'focus-visible:focus-ring focus-visible:-outline-offset-2', current
                    ? 'border-fill-strong bg-fill-strong text-fg-on-strong lg:bg-fill-subtle lg:text-fg-primary'
                    : 'border-border-default bg-bg-surface text-fg-muted hover:bg-fill-subtle hover:text-fg-primary lg:bg-transparent')}>
                  {body}
                  <LinkPendingReporter />
                </AppLink>
              )}
            </li>
          );
        })}
      </ul>
    </nav>
  );
}
