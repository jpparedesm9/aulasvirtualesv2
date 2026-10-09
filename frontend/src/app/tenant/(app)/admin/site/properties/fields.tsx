'use client';
import { ArrowDown, ArrowUp, Plus, Trash2 } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useId, type ReactNode } from 'react';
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

/** Aplica la edición de un idioma conservando los demás: el idioma por defecto vacío se conserva (es un error visible), los demás se quitan. */
export function withLocale(current: LocalizedText | undefined, locale: string, text: string, defaultLocale: string): LocalizedText {
  const next: LocalizedText = { ...current };
  if (text === '' && locale !== defaultLocale) delete next[locale];
  else next[locale] = text;
  return next;
}

/** Parche para `update` de un texto localizado de primer nivel: `undefined` borra la clave del idioma. */
export function localePatch(locale: string, text: string, defaultLocale: string): Record<string, string | undefined> {
  return { [locale]: text === '' && locale !== defaultLocale ? undefined : text };
}

/** ¿Todo el texto localizado está vacío? (un campo opcional así se elimina del bloque). */
export function isAllBlank(value: LocalizedText | undefined): boolean {
  return !value || Object.values(value).every((v) => v.trim() === '');
}

interface LocalizedFieldProps {
  label: string;
  value: LocalizedText | undefined;
  onChange: (locale: string, text: string) => void;
  /** Obligatorio en el idioma por defecto. */
  required?: boolean;
  hint?: ReactNode;
  /** El texto admite Markdown: se avisa de enlaces o marcas no admitidos. */
  markdown?: boolean;
  placeholder?: string;
}

function LocalizedInput({ label, value, onChange, required, hint, markdown, placeholder, multiline }: LocalizedFieldProps & { multiline: boolean }) {
  const t = useTranslations('admin.site.properties');
  const tc = useTranslations('common');
  const id = useId();
  const { locale, defaultLocale, locales } = usePanelLocale();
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
  const common = { id, value: text, placeholder, onChange: (e: { target: { value: string } }) => onChange(locale, e.target.value) };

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
  onChange: (href: string) => void;
  /** Ofrece las páginas internas más habituales. */
  suggestions?: boolean;
}

/** Dirección de un botón o enlace: ruta interna (`/…`) o URL https; se valida con la misma regla que el servidor. */
export function LinkField({ label, value, onChange, suggestions = true }: LinkFieldProps) {
  const t = useTranslations('admin.site.properties');
  const tc = useTranslations('common');
  const id = useId();
  const error = safeHref(value) === null ? t('linkInvalid') : undefined;
  return (
    <div className="grid gap-4">
      <Field htmlFor={id} label={label} error={error} required requiredLabel={tc('required')}>
        <Input id={id} inputMode="url" autoComplete="off" spellCheck={false} value={value} onChange={(e) => onChange(e.target.value)} />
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
  onLabelChange: (locale: string, text: string) => void;
  onHrefChange: (href: string) => void;
  /** Presente si el botón es opcional: «Quitar …». */
  onRemove?: () => void;
  removeLabel?: string;
}

/** Botón o enlace (texto localizado + dirección), opcionalmente quitable. */
export function ButtonFieldset({ legend, kind, value, onLabelChange, onHrefChange, onRemove, removeLabel }: ButtonFieldsetProps) {
  const t = useTranslations('admin.site.properties.labels');
  if (!value) return null;
  return (
    <fieldset className="grid gap-5 rounded-lg border border-border-subtle p-5">
      <legend className="px-2 text-sm font-medium text-fg-default">{legend}</legend>
      <LocalizedTextField label={t(kind === 'button' ? 'buttonLabel' : 'linkLabel')} value={value.label} onChange={onLabelChange} required />
      <LinkField label={t(kind === 'button' ? 'buttonHref' : 'linkHref')} value={value.href} onChange={onHrefChange} />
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

export interface ToggleFieldProps { label: string; checked: boolean; onChange: (checked: boolean) => void; disabled?: boolean }

export function ToggleField({ label, checked, onChange, disabled }: ToggleFieldProps) {
  const id = useId();
  return <Switch id={id} label={label} checked={checked} onCheckedChange={onChange} disabled={disabled} />;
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
  onChange: (items: T[]) => void;
  renderItem: (item: T, index: number, update: (next: T) => void) => ReactNode;
}

/** Lista con altas, bajas y reordenación con botones; respeta el mínimo y el máximo. */
export function ListEditor<T>({ legend, items, min, max, itemName, addLabel, newItem, onChange, renderItem }: ListEditorProps<T>) {
  const t = useTranslations('admin.site.properties.list');
  const move = (from: number, to: number) => {
    const next = [...items];
    const [item] = next.splice(from, 1);
    next.splice(to, 0, item as T);
    onChange(next);
  };
  const atMax = items.length >= max;
  return (
    <fieldset className="grid gap-5">
      <legend className="mb-4 text-sm font-semibold text-fg-primary">{legend}</legend>
      <ol className="grid gap-5">
        {items.map((item, i) => {
          const name = itemName(i + 1);
          return (
            // El índice es la identidad: los campos son controlados y no guardan estado propio.
            <li key={i}>
              <fieldset className="grid gap-5 rounded-lg border border-border-subtle p-5">
                <legend className="px-2 text-sm font-medium text-fg-default first-letter:uppercase">{name}</legend>
                {renderItem(item, i, (next) => onChange(items.map((x, j) => (j === i ? next : x))))}
                <div className="flex gap-3">
                  <IconButton size="sm" label={t('moveUp', { item: name })} disabled={i === 0} onClick={() => move(i, i - 1)}><ArrowUp aria-hidden strokeWidth={1.75} /></IconButton>
                  <IconButton size="sm" label={t('moveDown', { item: name })} disabled={i === items.length - 1} onClick={() => move(i, i + 1)}><ArrowDown aria-hidden strokeWidth={1.75} /></IconButton>
                  <IconButton size="sm" label={t('remove', { item: name })} disabled={items.length <= min} onClick={() => onChange(items.filter((_, j) => j !== i))}><Trash2 aria-hidden strokeWidth={1.75} /></IconButton>
                </div>
              </fieldset>
            </li>
          );
        })}
      </ol>
      <div className="flex flex-wrap items-center gap-4">
        <Button variant="secondary" size="sm" leading={<Plus aria-hidden strokeWidth={1.75} />} disabled={atMax} onClick={() => onChange([...items, newItem()])}>{addLabel}</Button>
        {atMax ? <span className="text-xs text-fg-muted">{t('max', { max })}</span> : null}
      </div>
    </fieldset>
  );
}
