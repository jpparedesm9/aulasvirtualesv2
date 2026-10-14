'use client';
import { ArrowDown, ArrowUp, Plus, Trash2 } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useEffect, useId, useMemo, useRef, useState, type ReactNode } from 'react';
import { Button, Field, IconButton, Input, Select, Switch, Textarea, type SelectOption } from '@/components/ui';
import { MAX_TEXT_LENGTH } from '@/lib/site/schema';
import { safeHref, unsafeMarkdownLinks } from '@/lib/site/safe-url';
import type { LocalizedText, SiteButton } from '@/lib/site/types';
import { localeName, usePanelLocale } from './context';

// ---------------------------------------------------------------- texto localizado

/** Puntos de código (la misma medida que el esquema y el servidor). */
export function codePointLength(s: string): number {
  let n = 0;
  for (const _ of s) n++;
  return n;
}

/** Clave de agrupación del deshacer: `bloque:campo:idioma` (sin idioma para campos no localizados). */
export function useCoalesceKey(): (path: string, locale?: string) => string {
  const { blockId } = usePanelLocale();
  return (path, locale) => (locale === undefined ? `${blockId}:${path}` : `${blockId}:${path}:${locale}`);
}

/**
 * Aplica la edición de un idioma conservando los demás: el idioma por defecto vacío se conserva (es un error visible); en los demás, el texto
 * vacío o en blanco quita la clave. Si se pasan `locales`, se descartan las claves de idiomas que la institución ya no admite.
 */
export function withLocale(current: LocalizedText | undefined, locale: string, text: string, defaultLocale: string, locales?: readonly string[]): LocalizedText {
  const next: LocalizedText = {};
  for (const [k, v] of Object.entries(current ?? {})) if (!locales || locales.includes(k)) next[k] = v;
  if (locale !== defaultLocale && text.trim() === '') delete next[locale];
  else next[locale] = text;
  return next;
}

/** Parche para `update` de un texto localizado de primer nivel: `undefined` borra la clave (la del idioma vacío y las de idiomas ya no admitidos). */
export function localePatch(locale: string, text: string, defaultLocale: string, current?: LocalizedText, locales?: readonly string[]): Record<string, string | undefined> {
  const patch: Record<string, string | undefined> = {};
  if (current && locales) for (const k of Object.keys(current)) if (!locales.includes(k)) patch[k] = undefined;
  patch[locale] = locale !== defaultLocale && text.trim() === '' ? undefined : text;
  return patch;
}

/** Edición de textos localizados con el idioma activo y la limpieza de idiomas no admitidos. */
export function useLocalizedEdit() {
  const { defaultLocale, locales } = usePanelLocale();
  return useMemo(() => {
    const merge = (current: LocalizedText | undefined, locale: string, text: string) => withLocale(current, locale, text, defaultLocale, locales);
    const patch = (current: LocalizedText | undefined, locale: string, text: string) => localePatch(locale, text, defaultLocale, current, locales);
    /** Campo opcional: si todo queda en blanco el parche es `undefined` y la clave se omite. */
    const optional = (current: LocalizedText | undefined, locale: string, text: string) => (isAllBlank(merge(current, locale, text)) ? undefined : patch(current, locale, text));
    return { merge, patch, optional };
  }, [defaultLocale, locales]);
}

/** ¿Todo el texto localizado está vacío? (un campo opcional así se elimina del bloque). */
export function isAllBlank(value: LocalizedText | undefined): boolean {
  return !value || Object.values(value).every((v) => v.trim() === '');
}

/** Elemento de lista con un texto opcional cambiado: si queda en blanco en todos los idiomas, la clave desaparece (nunca un texto vacío). */
export function withOptional<T extends object>(item: T, key: keyof T & string, value: LocalizedText): T {
  const { [key]: _old, ...rest } = item;
  return (isAllBlank(value) ? rest : { ...rest, [key]: value }) as T;
}

interface LocalizedFieldProps {
  label: string;
  value: LocalizedText | undefined;
  /** `coalesce` agrupa la ráfaga de escritura en un paso de deshacer. */
  onChange: (locale: string, text: string, coalesce: string) => void;
  /** Ruta del campo en las propiedades del bloque (`title`, `columns.2.text`): forma la clave del deshacer. */
  path: string;
  /** Obligatorio en el idioma por defecto. */
  required?: boolean;
  hint?: ReactNode;
  /** El texto admite Markdown: se avisa de enlaces o marcas no admitidos. */
  markdown?: boolean;
  placeholder?: string;
}

function LocalizedInput({ label, value, onChange, path, required, hint, markdown, placeholder, multiline }: LocalizedFieldProps & { multiline: boolean }) {
  const t = useTranslations('admin.site.properties');
  const tc = useTranslations('common');
  const id = useId();
  const { locale, defaultLocale, locales } = usePanelLocale();
  const key = useCoalesceKey();
  const text = value?.[locale] ?? '';
  const isDefault = locale === defaultLocale;
  const othersFilled = Object.entries(value ?? {}).some(([l, v]) => l !== defaultLocale && v.trim() !== '');
  const count = codePointLength(text);

  let error: string | undefined;
  if (isDefault && text.trim() === '' && (required || othersFilled)) error = t('required');
  else if (count > MAX_TEXT_LENGTH) error = t('tooLong', { max: MAX_TEXT_LENGTH });
  else if (markdown && unsafeMarkdownLinks(text).length > 0) error = t('markdownUnsafe');

  const counter = count >= MAX_TEXT_LENGTH * 0.9 ? t('counter', { count, max: MAX_TEXT_LENGTH }) : null;
  const help = hint || counter ? <>{hint}{hint && counter ? ' ' : null}{counter}</> : undefined;
  const fullLabel = locales.length > 1 ? `${label} (${localeName(locale)})` : label;
  const common = { id, value: text, placeholder, onChange: (e: { target: { value: string } }) => onChange(locale, e.target.value, key(path, locale)) };

  return (
    <Field htmlFor={id} label={fullLabel} help={help} error={error} required={required && isDefault} requiredLabel={tc('required')}>
      {multiline ? <Textarea rows={3} {...common} /> : <Input autoComplete="off" {...common} />}
    </Field>
  );
}

/** Texto localizado de una línea. */
export function LocalizedTextField(props: LocalizedFieldProps) {
  return <LocalizedInput {...props} multiline={false} />;
}

/** Texto localizado de varias líneas (con `markdown`, avisa de enlaces no admitidos). */
export function LocalizedTextArea(props: LocalizedFieldProps) {
  return <LocalizedInput {...props} multiline />;
}

// ---------------------------------------------------------------- enlaces

const INTERNAL_PAGES = [{ key: 'home', href: '/' }, { key: 'login', href: '/login' }, { key: 'courses', href: '/courses' }] as const;

export interface LinkFieldProps {
  label: string;
  value: string;
  onChange: (href: string, coalesce?: string) => void;
  /** Ruta del campo (`primaryButton.href`): forma la clave del deshacer. */
  path: string;
  /** Ofrece las páginas internas más habituales. */
  suggestions?: boolean;
}

/** Dirección de un botón o enlace: ruta interna (`/…`) o URL https; se valida con la misma regla que el servidor. */
export function LinkField({ label, value, onChange, path, suggestions = true }: LinkFieldProps) {
  const t = useTranslations('admin.site.properties');
  const tc = useTranslations('common');
  const id = useId();
  const key = useCoalesceKey();
  const error = safeHref(value) === null ? t('linkInvalid') : undefined;
  return (
    <div className="grid gap-4">
      <Field htmlFor={id} label={label} error={error} required requiredLabel={tc('required')}>
        <Input id={id} inputMode="url" autoComplete="off" spellCheck={false} value={value} onChange={(e) => onChange(e.target.value, key(path))} />
      </Field>
      {suggestions ? (
        <div role="group" aria-label={t('internalPages')} className="flex flex-wrap gap-3">
          {INTERNAL_PAGES.map((p) => (
            <Button key={p.href} variant="ghost" size="sm" onClick={() => onChange(p.href)}>{t(`pages.${p.key}`)} ({p.href})</Button>
          ))}
        </div>
      ) : null}
    </div>
  );
}

export interface ButtonFieldsetProps {
  legend: string;
  kind: 'button' | 'link';
  value: SiteButton | undefined;
  /** Ruta base del botón (`primaryButton`, `columns.1`...): `label` y `href` cuelgan de ella. */
  path: string;
  onLabelChange: (locale: string, text: string, coalesce: string) => void;
  onHrefChange: (href: string, coalesce?: string) => void;
  /** Presente si el botón es opcional: «Quitar …». */
  onRemove?: () => void;
  removeLabel?: string;
}

/** Botón o enlace (texto localizado + dirección), opcionalmente quitable. */
export function ButtonFieldset({ legend, kind, value, path, onLabelChange, onHrefChange, onRemove, removeLabel }: ButtonFieldsetProps) {
  const t = useTranslations('admin.site.properties.labels');
  if (!value) return null;
  return (
    <fieldset className="grid gap-5 rounded-lg border border-border-subtle p-5">
      <legend className="px-2 text-sm font-medium text-fg-default">{legend}</legend>
      <LocalizedTextField label={t(kind === 'button' ? 'buttonLabel' : 'linkLabel')} value={value.label} onChange={onLabelChange} path={`${path}.label`} required />
      <LinkField label={t(kind === 'button' ? 'buttonHref' : 'linkHref')} value={value.href} onChange={onHrefChange} path={`${path}.href`} />
      {onRemove ? (
        <div><Button variant="secondary" size="sm" leading={<Trash2 aria-hidden strokeWidth={1.75} />} onClick={onRemove}>{removeLabel}</Button></div>
      ) : null}
    </fieldset>
  );
}

// ---------------------------------------------------------------- selección y conmutador

export interface SelectFieldProps {
  label: string;
  value: string;
  onChange: (value: string) => void;
  options: SelectOption[];
  /** Vista previa (p. ej. un icono) junto al selector. */
  preview?: ReactNode;
}

export function SelectField({ label, value, onChange, options, preview }: SelectFieldProps) {
  const id = useId();
  return (
    <Field htmlFor={id} label={label}>
      {preview ? (
        <div className="flex items-center gap-4">
          <span aria-hidden className="inline-flex size-control shrink-0 items-center justify-center rounded-md bg-accent-soft text-fg-link [&_svg]:size-icon">{preview}</span>
          <Select id={id} value={value} onValueChange={onChange} options={options} />
        </div>
      ) : (
        <Select id={id} value={value} onValueChange={onChange} options={options} />
      )}
    </Field>
  );
}

export interface ToggleFieldProps { label: string; checked: boolean; onChange: (checked: boolean) => void; disabled?: boolean; /** Id del texto de ayuda que describe el conmutador. */ describedBy?: string }

export function ToggleField({ label, checked, onChange, disabled, describedBy }: ToggleFieldProps) {
  const id = useId();
  return <Switch id={id} label={label} checked={checked} onCheckedChange={onChange} disabled={disabled} aria-describedby={describedBy} />;
}

// ---------------------------------------------------------------- listas

export interface ListEditorProps<T> {
  legend: string;
  items: readonly T[];
  min: number;
  max: number;
  /** «columna 2»: se usa en los títulos y en las etiquetas de los botones. */
  itemName: (n: number) => string;
  addLabel: string;
  newItem: () => T;
  /** Sin `coalesce` cada cambio estructural es su propio paso de deshacer. */
  onChange: (items: T[], coalesce?: string) => void;
  renderItem: (item: T, index: number, update: (next: T, coalesce?: string) => void) => ReactNode;
}

let itemSeq = 0;
const nextItemId = () => `item-${++itemSeq}`;

type PendingFocus = { kind: 'move'; index: number; direction: 'up' | 'down' } | { kind: 'remove'; index: number; remaining: number } | { kind: 'add' };

const FIRST_CONTROL = 'input, textarea, [role="combobox"]';

/**
 * Lista con altas, bajas y reordenación con botones; respeta el mínimo y el máximo. Cada elemento tiene un id propio (clave estable) para que
 * React no reutilice nodos al reordenar; el foco sigue al elemento movido y los cambios de posición se anuncian.
 */
export function ListEditor<T>({ legend, items, min, max, itemName, addLabel, newItem, onChange, renderItem }: ListEditorProps<T>) {
  const t = useTranslations('admin.site.properties.list');
  const [ids, setIds] = useState<string[]>(() => items.map(nextItemId));
  // Si la lista cambia desde fuera (deshacer), los ids se ajustan a su longitud.
  if (ids.length !== items.length) setIds(items.map((_, i) => ids[i] ?? nextItemId()));
  const listRef = useRef<HTMLOListElement>(null);
  const addRef = useRef<HTMLButtonElement>(null);
  const pending = useRef<PendingFocus | null>(null);
  const [announcement, setAnnouncement] = useState({ text: '', seq: 0 });

  // El foco se coloca tras el render que aplica el cambio: nunca queda en un botón que acaba de desaparecer.
  // Sin lista de dependencias: la petición se consume en el primer render que sigue a la acción, haya cambiado `items` o no
  // (un cambio sin efecto no debe dejar un foco pendiente que se robe la siguiente pulsación).
  useEffect(() => {
    const p = pending.current;
    pending.current = null;
    if (!p) return;
    const rows = listRef.current?.children;
    const first = (index: number) => (rows?.[index]?.querySelector(FIRST_CONTROL) as HTMLElement | null | undefined);
    if (p.kind === 'add') first(items.length - 1)?.focus();
    else if (p.kind === 'remove') {
      if (p.remaining === 0) addRef.current?.focus();
      else first(p.index < p.remaining ? p.index : p.remaining - 1)?.focus();
    } else {
      const row = rows?.[p.index];
      const wanted = row?.querySelector<HTMLButtonElement>(`[data-list-action="${p.direction}"]`);
      const other = row?.querySelector<HTMLButtonElement>(`[data-list-action="${p.direction === 'up' ? 'down' : 'up'}"]`);
      (wanted && !wanted.disabled ? wanted : other)?.focus();
    }
  });

  const move = (from: number, to: number) => {
    const next = [...items];
    const [item] = next.splice(from, 1);
    next.splice(to, 0, item as T);
    // Intercambiar elementos iguales no cambia nada: ni se anuncia ni se pide foco.
    if (from === to || JSON.stringify(next) === JSON.stringify(items)) return;
    const nextIds = [...ids];
    const [id] = nextIds.splice(from, 1);
    nextIds.splice(to, 0, id as string);
    setIds(nextIds);
    pending.current = { kind: 'move', index: to, direction: to > from ? 'down' : 'up' };
    const name = itemName(from + 1);
    setAnnouncement((a) => ({ text: t('moved', { item: name.charAt(0).toLocaleUpperCase() + name.slice(1), position: to + 1, total: items.length }), seq: a.seq + 1 }));
    onChange(next);
  };
  const remove = (index: number) => {
    setIds(ids.filter((_, j) => j !== index));
    pending.current = { kind: 'remove', index, remaining: items.length - 1 };
    onChange(items.filter((_, j) => j !== index));
  };
  const add = () => {
    setIds([...ids, nextItemId()]);
    pending.current = { kind: 'add' };
    onChange([...items, newItem()]);
  };
  const atMax = items.length >= max;
  return (
    <fieldset className="grid gap-5">
      <legend className="mb-4 text-sm font-semibold text-fg-primary">{legend}</legend>
      <ol ref={listRef} className="grid gap-5">
        {items.map((item, i) => {
          const name = itemName(i + 1);
          return (
            <li key={ids[i] ?? i}>
              <fieldset className="grid gap-5 rounded-lg border border-border-subtle p-5">
                <legend className="px-2 text-sm font-medium text-fg-default first-letter:uppercase">{name}</legend>
                {renderItem(item, i, (next, coalesce) => onChange(items.map((x, j) => (j === i ? next : x)), coalesce))}
                <div className="flex gap-3">
                  <IconButton size="sm" label={t('moveUp', { item: name })} data-list-action="up" disabled={i === 0} onClick={() => move(i, i - 1)}><ArrowUp aria-hidden strokeWidth={1.75} /></IconButton>
                  <IconButton size="sm" label={t('moveDown', { item: name })} data-list-action="down" disabled={i === items.length - 1} onClick={() => move(i, i + 1)}><ArrowDown aria-hidden strokeWidth={1.75} /></IconButton>
                  <IconButton size="sm" label={t('remove', { item: name })} disabled={items.length <= min} onClick={() => remove(i)}><Trash2 aria-hidden strokeWidth={1.75} /></IconButton>
                </div>
              </fieldset>
            </li>
          );
        })}
      </ol>
      <div className="flex flex-wrap items-center gap-4">
        <Button ref={addRef} variant="secondary" size="sm" leading={<Plus aria-hidden strokeWidth={1.75} />} disabled={atMax} onClick={add}>{addLabel}</Button>
        {atMax ? <span className="text-xs text-fg-muted">{t('max', { max })}</span> : null}
      </div>
      <div aria-live="polite" aria-atomic="true" className="sr-only"><p key={announcement.seq}>{announcement.text}</p></div>
    </fieldset>
  );
}
