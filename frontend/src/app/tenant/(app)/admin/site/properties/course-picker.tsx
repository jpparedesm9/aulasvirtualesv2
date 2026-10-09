'use client';
import { ArrowDown, ArrowUp, Trash2 } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useEffect, useId, useMemo, useRef, useState } from 'react';
import { Badge, Button, Checkbox, Field, FormMessage, IconButton, Input } from '@/components/ui';
import { MAX_FEATURED_COURSES, toPickerCourse, useSiteCourses, type PickerCourse } from '@/lib/site/client';
import { useCourseLookup, useEditorData } from '../editor-data';

export interface CoursePickerProps {
  /** Ids elegidos, en el orden en que se mostrarán. */
  value: readonly string[];
  onChange: (ids: string[]) => void;
  /** Mínimo uno: dejar la lista vacía no se guarda y se avisa (el diálogo de alta lo comprueba al enviar). */
  keepOne?: boolean;
}

const SEARCH_DELAY_MS = 250;

/** Lista de comprobación de los cursos de la institución (con buscador) y orden de los elegidos con Subir/Bajar. */
export function CoursePicker({ value, onChange, keepOne = false }: CoursePickerProps) {
  const t = useTranslations('admin.site.properties.courses');
  const searchId = useId();
  const baseId = useId();
  const { registerCourses } = useEditorData();
  const [search, setSearch] = useState('');
  const [query, setQuery] = useState('');
  const [tooFew, setTooFew] = useState(false);
  const [moved, setMoved] = useState({ text: '', seq: 0 });
  const pendingFocus = useRef<{ id: string; direction: 'up' | 'down' } | null>(null);
  const listRef = useRef<HTMLOListElement>(null);

  useEffect(() => {
    const timer = setTimeout(() => setQuery(search), SEARCH_DELAY_MS);
    return () => clearTimeout(timer);
  }, [search]);

  const { data, isPending, isError, refetch } = useSiteCourses({ enabled: true, query });
  const listed = useMemo(() => data?.content.map(toPickerCourse) ?? [], [data]);
  useEffect(() => { if (listed.length > 0) registerCourses(listed); }, [listed, registerCourses]);
  const listedById = useMemo(() => Object.fromEntries(listed.map((c) => [c.id, c])), [listed]);
  // Los elegidos que no salen en la lista (más de 100 cursos, o fuera de la búsqueda) se piden por id: solo «no disponible» si no existen.
  const { byId, state } = useCourseLookup(value, !isPending, listedById);

  const nameOf = (id: string) => byId[id]?.fullName ?? (state(id) === 'loading' ? t('loadingOne') : state(id) === 'failed' ? t('lookupFailed') : t('unknown'));
  const selected = new Set(value);
  const atLimit = value.length >= MAX_FEATURED_COURSES;

  const commit = (next: string[]) => {
    if (keepOne && next.length === 0) { setTooFew(true); return; }
    setTooFew(false);
    onChange(next);
  };
  const toggle = (id: string, checked: boolean) => {
    if (checked) { if (!atLimit && !selected.has(id)) commit([...value, id]); }
    else commit(value.filter((x) => x !== id));
  };
  const move = (from: number, to: number) => {
    const next = [...value];
    const [id] = next.splice(from, 1);
    next.splice(to, 0, id as string);
    pendingFocus.current = { id: id as string, direction: to > from ? 'down' : 'up' };
    const name = nameOf(id as string);
    setMoved((m) => ({ text: t('moved', { name, position: to + 1, total: value.length }), seq: m.seq + 1 }));
    commit(next);
  };
  // El foco sigue al curso movido (a su otro botón si ya está en un extremo): nunca se queda en un botón desactivado.
  useEffect(() => {
    const p = pendingFocus.current;
    pendingFocus.current = null;
    if (!p) return;
    const item = Array.from(listRef.current?.children ?? []).find((li) => (li as HTMLElement).dataset.courseId === p.id);
    const wanted = item?.querySelector<HTMLButtonElement>(`[data-move="${p.direction}"]`);
    const other = item?.querySelector<HTMLButtonElement>(`[data-move="${p.direction === 'up' ? 'down' : 'up'}"]`);
    (wanted && !wanted.disabled ? wanted : other)?.focus();
  }, [value]);

  return (
    <fieldset className="grid gap-5">
      <legend className="mb-3 text-sm font-semibold text-fg-primary">{t('legend')}</legend>
      {/* Enter no envía el formulario que contenga el selector (el diálogo de alta): la búsqueda ya es en vivo. */}
      <Field htmlFor={searchId} label={t('search')} help={t('searchHint', { max: MAX_FEATURED_COURSES })}>
        <Input id={searchId} type="search" autoComplete="off" value={search} onChange={(e) => setSearch(e.target.value)} onKeyDown={(e) => { if (e.key === 'Enter') e.preventDefault(); }} />
      </Field>
      <p role="status" className="text-xs text-fg-muted">
        {t('count', { count: value.length, max: MAX_FEATURED_COURSES })}{atLimit ? <> {t('max', { max: MAX_FEATURED_COURSES })}</> : null}
      </p>
      {tooFew ? <FormMessage tone="error">{t('atLeastOne')}</FormMessage> : null}

      {isPending ? <p role="status" className="text-sm text-fg-muted">{t('loading')}</p>
        : isError ? (
          <div className="grid justify-items-start gap-3">
            <FormMessage tone="error">{t('error')}</FormMessage>
            <Button variant="secondary" size="sm" onClick={() => void refetch()}>{t('retry')}</Button>
          </div>
        ) : listed.length === 0 ? <p className="text-sm text-fg-muted">{query.trim() ? t('noMatches') : t('empty')}</p>
        : (
          <ul className="grid max-h-72 gap-3 overflow-y-auto pr-1">
            {listed.map((c) => {
              const id = `${baseId}-${c.id}`;
              const checked = selected.has(c.id);
              return (
                <li key={c.id} className="flex items-start gap-5">
                  <Checkbox id={id} checked={checked} disabled={!checked && atLimit} onCheckedChange={(on) => toggle(c.id, on)} aria-describedby={c.visible ? undefined : `${id}-note`} />
                  <div className="grid gap-0.5">
                    <label htmlFor={id} className="text-sm font-medium text-fg-default">{c.fullName} · {c.shortName}</label>
                    {c.visible ? null : (
                      <p id={`${id}-note`} className="flex flex-wrap items-center gap-2 text-xs text-fg-muted"><Badge size="sm" tone="warning">{t('hiddenBadge')}</Badge>{t('hiddenNote')}</p>
                    )}
                  </div>
                </li>
              );
            })}
          </ul>
        )}

      {value.length > 0 ? (
        <div className="grid gap-3">
          <p id={`${baseId}-order`} className="text-sm font-medium text-fg-default">{t('orderLegend')}</p>
          <p className="text-xs text-fg-muted">{t('orderHint')}</p>
          <ol ref={listRef} aria-labelledby={`${baseId}-order`} className="grid gap-2">
            {value.map((id, i) => {
              const c = byId[id];
              const name = nameOf(id);
              return (
                <li key={id} data-course-id={id} className="flex items-center gap-3 rounded-md border border-border-subtle px-4 py-2">
                  <span className="min-w-0 flex-1 truncate text-sm text-fg-default">{name}{c && !c.visible ? <Badge size="sm" tone="warning" className="ml-2">{t('hiddenBadge')}</Badge> : null}</span>
                  <IconButton size="sm" label={t('moveUp', { name })} data-move="up" disabled={i === 0} onClick={() => move(i, i - 1)}><ArrowUp aria-hidden strokeWidth={1.75} /></IconButton>
                  <IconButton size="sm" label={t('moveDown', { name })} data-move="down" disabled={i === value.length - 1} onClick={() => move(i, i + 1)}><ArrowDown aria-hidden strokeWidth={1.75} /></IconButton>
                  <IconButton size="sm" label={t('remove', { name })} onClick={() => commit(value.filter((x) => x !== id))}><Trash2 aria-hidden strokeWidth={1.75} /></IconButton>
                </li>
              );
            })}
          </ol>
        </div>
      ) : null}
      <div aria-live="polite" aria-atomic="true" className="sr-only"><p key={moved.seq}>{moved.text}</p></div>
    </fieldset>
  );
}
