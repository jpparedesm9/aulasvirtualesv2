import { CalendarCheck, KeyRound, Lock, Users } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { cn } from '@/lib/utils/cn';
import { CHIP } from './tokens';
import { Fragment } from './ui-fragment';

export type SegmentId = 'Colegios' | 'Universidades' | 'Empresas' | 'Academias';

/**
 * Una escena por tipo de institución: cada pestaña enseña una situación distinta, con otra forma de interfaz y no solo otro texto.
 * Colegios: cohortes por grado · Universidades: periodos con cierre en solo lectura e importación · Empresas: cursos por área detrás de
 * acceso restringido · Academias: catálogo público con inscripción autónoma por clave. Datos de muestra; la pieza es decorativa
 * (`Fragment` es `aria-hidden`) porque el texto de la pestaña ya lo dice.
 */
export function SegmentScene({ id }: { id: SegmentId }) {
  const t = useTranslations('landing');
  const title = t(`scene${id}Title`);
  const aside = t(`scene${id}Aside`);
  const rows = (['1', '2', '3'] as const).map((n) => ({ label: t(`scene${id}${n}`), chip: t(`scene${id}${n}Chip`) }));

  if (id === 'Colegios') {
    return (
      <Fragment title={title} aside={aside} className="mx-auto max-w-md">
        <ul className="grid gap-3">
          {rows.map((r) => (
            <li key={r.label} className="flex items-center gap-4 rounded-md bg-bg-sunken px-5 py-4">
              <Users aria-hidden className="size-icon shrink-0 text-fg-link" />
              <span className="min-w-0 flex-1 truncate text-sm font-medium text-fg-primary">{r.label}</span>
              <span className={cn(CHIP, 'bg-accent-soft text-fg-link')}>{r.chip}</span>
            </li>
          ))}
        </ul>
      </Fragment>
    );
  }

  if (id === 'Universidades') {
    const tones = ['bg-status-success-soft text-status-success-fg', 'bg-fill-subtle text-fg-muted', 'bg-status-info-soft text-status-info-fg'];
    return (
      <Fragment title={title} aside={aside} className="mx-auto max-w-md">
        <ol className="grid">
          {rows.map((r, i) => (
            <li key={r.label} className="relative flex items-center gap-4 py-4 pl-8">
              <span aria-hidden className={cn('absolute left-0 top-1/2 size-4 -translate-y-1/2 rounded-full', i === 0 ? 'bg-status-success' : i === 1 ? 'bg-border-strong' : 'bg-status-info')} />
              {i < rows.length - 1 ? <span aria-hidden className="absolute -bottom-px left-2 top-1/2 w-px bg-border-default" /> : null}
              <span className="min-w-0 flex-1 truncate text-sm text-fg-primary">{r.label}</span>
              <span className={cn(CHIP, tones[i])}>{r.chip}</span>
            </li>
          ))}
        </ol>
        <span aria-hidden className="block h-1.5 overflow-hidden rounded-full bg-fill-subtle-hover"><span className="block h-full w-full rounded-full bg-status-info" /></span>
      </Fragment>
    );
  }

  if (id === 'Empresas') {
    return (
      <Fragment title={title} aside={aside} className="mx-auto max-w-md">
        <ul className="grid">
          {rows.map((r, i) => (
            <li key={r.label} className="flex items-center gap-4 border-b border-border-subtle py-4 last:border-b-0">
              {i === 2 ? <CalendarCheck aria-hidden className="size-icon shrink-0 text-fg-muted" /> : <Lock aria-hidden className="size-icon shrink-0 text-fg-muted" />}
              <span className="min-w-0 flex-1 truncate text-sm text-fg-primary">{r.label}</span>
              <span className={cn(CHIP, i === 1 ? 'bg-status-warning-soft text-status-warning-fg' : 'bg-fill-subtle text-fg-muted')}>{r.chip}</span>
            </li>
          ))}
        </ul>
      </Fragment>
    );
  }

  return (
    <Fragment title={title} aside={aside} className="mx-auto max-w-md">
      <ul className="grid gap-3">
        {rows.map((r, i) => (
          <li key={r.label} className="grid gap-3 rounded-md bg-bg-sunken p-4">
            <span className="text-sm font-medium text-fg-primary">{r.label}</span>
            <span className={cn(CHIP, 'inline-flex items-center gap-2 justify-self-start', i < 2 ? 'bg-accent-soft text-fg-link' : 'bg-fill-subtle text-fg-muted')}>
              {i < 2 ? <KeyRound aria-hidden className="size-icon-sm" /> : null}{r.chip}
            </span>
          </li>
        ))}
      </ul>
    </Fragment>
  );
}
