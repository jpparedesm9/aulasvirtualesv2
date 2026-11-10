'use client';
import { ChevronRight } from 'lucide-react';
import { useFormatter, useTranslations } from 'next-intl';
import { useState, type ReactNode } from 'react';
import { ColorField, Field, FormMessage, Input, RadioGroup, Select } from '@/components/ui';
import { violationKey, type ContrastViolation } from '@/lib/theme/contrast';
import { getTokenAt } from '@/lib/theme/editor';
import { ALLOWED_FONTS } from '@/lib/theme/fonts';
import { COLOR_GROUPS, type ThemeTokens } from '@/lib/theme/schema';

export interface TokenFieldsProps {
  base: ThemeTokens;
  current: ThemeTokens;
  onChange: (path: string, value: unknown) => void;
  /** Errores por ruta de token (`color.accent.default`) devueltos por el backend. */
  errors: Record<string, string>;
  /** Violaciones de contraste del estado actual. */
  contrast: ContrastViolation[];
  /** Claves `violationKey` que ya incumplían al cargar y no han empeorado: se muestran como aviso, no como error. */
  savedKeys: ReadonlySet<string>;
}

const HEX = /^#[0-9a-fA-F]{6}$/;
const GROUP_KEY = { bg: 'groupColorBg', fg: 'groupColorFg', border: 'groupColorBorder', fill: 'groupColorFill', accent: 'groupColorAccent', status: 'groupColorStatus' } as const;
const FONT_KEYS = ['sans', 'display', 'serif', 'mono'] as const;
const RADIUS_KEYS = ['sm', 'md', 'lg', 'xl', '2xl'] as const;

/** Entero acotado con borrador local: solo emite valores completos y dentro de rango; al salir del campo recupera el último válido. */
function NumberField({ id, value, min, max, invalid, onCommit, ...aria }: { id: string; value: number; min: number; max: number; invalid?: boolean; onCommit: (n: number) => void; 'aria-describedby'?: string; 'aria-invalid'?: boolean }) {
  const [draft, setDraft] = useState(String(value));
  const [synced, setSynced] = useState(value);
  if (value !== synced) {
    setSynced(value);
    setDraft(String(value));
  }
  const n = Number(draft);
  const valid = draft.trim() !== '' && Number.isInteger(n) && n >= min && n <= max;
  return (
    <Input id={id} type="number" inputMode="numeric" min={min} max={max} step={1} value={draft} invalid={invalid || !valid} {...aria}
      onChange={(e) => {
        setDraft(e.target.value);
        const next = Number(e.target.value);
        if (e.target.value.trim() !== '' && Number.isInteger(next) && next >= min && next <= max) onCommit(next);
      }}
      onBlur={() => { if (!valid) setDraft(String(value)); }} />
  );
}

function Group({ title, open, children }: { title: string; open?: boolean; children: ReactNode }) {
  // Una vez abierto por un error se queda abierto aunque el error se corrija (la persona puede cerrarlo a mano).
  const [latched, setLatched] = useState(Boolean(open));
  if (open && !latched) setLatched(true);
  return (
    <details open={latched} className="group rounded-lg bg-bg-surface ring-1 ring-inset ring-border-subtle">
      <summary className="flex cursor-pointer list-none items-center gap-4 rounded-lg px-6 py-5 text-sm font-semibold text-fg-primary focus-visible:focus-ring [&::-webkit-details-marker]:hidden">
        <ChevronRight className="size-icon shrink-0 text-fg-subtle transition-transform duration-150 group-open:rotate-90 motion-reduce:transition-none" strokeWidth={1.75} aria-hidden />
        {title}
      </summary>
      <div className="grid gap-6 border-t border-border-subtle p-6">{children}</div>
    </details>
  );
}

function RadioSetting({ legend, value, onValueChange, options, error }: { legend: string; value: string; onValueChange: (v: string) => void; options: { value: string; label: string }[]; error?: string }) {
  return (
    <fieldset className="grid gap-4">
      <legend className="mb-4 text-sm font-medium text-fg-default">{legend}</legend>
      <RadioGroup orientation="horizontal" aria-label={legend} value={value} onValueChange={onValueChange} options={options} />
      {error ? <FormMessage tone="error">{error}</FormMessage> : null}
    </fieldset>
  );
}

/** La peor violación (menor proporción relativa a su mínimo) de una lista. */
const worst = (list: ContrastViolation[]): ContrastViolation | undefined =>
  list.reduce<ContrastViolation | undefined>((w, v) => (!w || v.ratio / v.min < w.ratio / w.min ? v : w), undefined);

export function TokenFields({ base, current, onChange, errors, contrast, savedKeys }: TokenFieldsProps) {
  const t = useTranslations('admin.theme');
  const format = useFormatter();
  // Por campo: un error nuevo gana a un aviso; entre varios del mismo tipo, el peor.
  const contrastErrors = new Map<string, ContrastViolation>();
  const contrastWarnings = new Map<string, ContrastViolation>();
  for (const [map, list] of [[contrastErrors, contrast.filter((v) => !savedKeys.has(violationKey(v)))], [contrastWarnings, contrast.filter((v) => savedKeys.has(violationKey(v)))]] as const) {
    for (const path of new Set(list.map((v) => v.path))) map.set(path, worst(list.filter((v) => v.path === path))!);
  }
  const hasError = (prefix: string) => [...Object.keys(errors), ...contrastErrors.keys()].some((p) => p === prefix || p.startsWith(`${prefix}.`));
  const tokenLabel = (path: string) => {
    const [, group, key] = path.split('.') as [string, keyof typeof COLOR_GROUPS, string];
    return `${t(GROUP_KEY[group])} · ${key}`;
  };
  const num = (n: number) => format.number(n, { maximumFractionDigits: 2 });
  const contrastText = (v: ContrastViolation) => t('contrastRatio', { ratio: num(v.ratio), background: tokenLabel(v.against), min: num(v.min) });
  const text = (path: string) => String(getTokenAt(current, path));

  const colorField = (group: keyof typeof COLOR_GROUPS, key: string) => {
    const path = `color.${group}.${key}`;
    const label = `${t(GROUP_KEY[group])} · ${key}`;
    const value = text(path);
    const changed = value !== String(getTokenAt(base, path));
    const failing = contrastErrors.get(path);
    const warning = failing ? undefined : contrastWarnings.get(path);
    // El texto local es el vivo; el del backend solo se muestra mientras el cálculo local no diga nada del campo.
    const error = failing ? contrastText(failing) : errors[path];
    return (
      <Field key={path} htmlFor={`token-${path}`} label={label} error={error} help={warning ? <span className="text-status-warning-fg">{t('contrastWarningPrefix')}{contrastText(warning)}</span> : undefined}>
        <ColorField id={`token-${path}`} aria-label={label} value={value} invalid={error ? true : undefined}
          onChange={(hex) => { if (HEX.test(hex)) onChange(path, hex.toLowerCase()); }}
          onReset={changed ? () => onChange(path, getTokenAt(base, path)) : undefined} resetLabel={t('resetToken')} />
      </Field>
    );
  };

  const numberField = (path: string, label: string, min: number, max: number) => (
    <Field key={path} htmlFor={`token-${path}`} label={label} error={errors[path]} help={errors[path] ? undefined : t('numberRange', { min, max })}>
      <NumberField id={`token-${path}`} value={Number(getTokenAt(current, path))} min={min} max={max} invalid={errors[path] ? true : undefined} onCommit={(n) => onChange(path, n)} />
    </Field>
  );

  return (
    <div className="grid gap-5">
      {(Object.keys(COLOR_GROUPS) as (keyof typeof COLOR_GROUPS)[]).map((group) => (
        <Group key={group} title={t(GROUP_KEY[group])} open={group === 'accent' || hasError(`color.${group}`)}>
          {COLOR_GROUPS[group].map((key) => colorField(group, key))}
        </Group>
      ))}
      <Group title={t('groupFont')} open={hasError('font')}>
        {FONT_KEYS.map((k) => (
          <Field key={k} htmlFor={`token-font.${k}`} label={`${t('groupFont')} · ${k}`} error={errors[`font.${k}`]}>
            <Select id={`token-font.${k}`} value={text(`font.${k}`)} onValueChange={(v) => onChange(`font.${k}`, v)} invalid={errors[`font.${k}`] ? true : undefined}
              options={ALLOWED_FONTS.map((f) => ({ value: f, label: f }))} />
          </Field>
        ))}
        {numberField('font.baseSizePx', t('fontBaseSize'), 12, 20)}
      </Group>
      <Group title={t('groupRadius')} open={hasError('radius')}>
        {RADIUS_KEYS.map((k) => numberField(`radius.${k}`, `${t('groupRadius')} · ${k}`, 0, 32))}
      </Group>
      <Group title={t('groupLayout')} open={hasError('layout') || hasError('colorScheme')}>
        <RadioSetting legend={t('navStyle')} value={current.layout.navStyle} onValueChange={(v) => onChange('layout.navStyle', v)} error={errors['layout.navStyle']}
          options={[{ value: 'sidebar', label: t('sidebar') }, { value: 'topbar', label: t('topbar') }]} />
        <RadioSetting legend={t('density')} value={current.layout.density} onValueChange={(v) => onChange('layout.density', v)} error={errors['layout.density']}
          options={[{ value: 'comfortable', label: t('comfortable') }, { value: 'compact', label: t('compact') }]} />
        {numberField('layout.sidebarWidthPx', t('sidebarWidth'), 200, 320)}
        <RadioSetting legend={t('colorScheme')} value={current.colorScheme} onValueChange={(v) => onChange('colorScheme', v)} error={errors.colorScheme}
          options={[{ value: 'light', label: t('light') }, { value: 'dark', label: t('dark') }]} />
      </Group>
    </div>
  );
}
