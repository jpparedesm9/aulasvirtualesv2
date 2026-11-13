'use client';
import { Trash2 } from 'lucide-react';
import { useLocale, useTranslations } from 'next-intl';
import { useId, useRef, useState, type FormEvent } from 'react';
import { Alert, Button, Field, IconButton, Input, Switch, useToast } from '@/components/ui';
import { inputClassName } from '@/components/ui/input';
import { baseField, errorKey, fieldProblems } from '@/lib/gradebook/errors';
import { formatDecimal, formatPoints, parseDecimal } from '@/lib/gradebook/format';
import { useSaveGradingScheme } from '@/lib/gradebook/hooks';
import type { Band, GradingScheme } from '@/lib/gradebook/types';
import { cn } from '@/lib/utils/cn';

/** Nota mínima por defecto de una escala (como `GradingScheme.defaultPassing`): 7 sobre 10, 70 sobre 100. */
const defaultPassing = (scale: number) => (scale === 100 ? 70 : 7);
const MAX_BANDS = 20;
const MAX_LABEL = 40;

/** Un rango en edición: lo escrito en cada campo. `key`: estable mientras se edita (los rangos se añaden y se quitan). */
export interface BandDraft { key: number; from: string; to: string; label: string }
/** Un error de un rango; `expected`: dónde debía empezar (en unidades), para «hueco» y «solape». */
export interface BandError { reason: string; expected?: number }

/**
 * Reglas de las equivalencias (Ruling 6, como `SchemeValidator`): números de 0 a la escala con 2 decimales; el primero empieza en 0, cada uno
 * una centésima después de donde acaba el anterior (antes es un solape, después un hueco), «hasta» no baja de «desde» y el último acaba en
 * la escala; etiqueta de 1 a 40 caracteres. Devuelve los errores por `índice.campo` (`1.from`, `0.label`).
 */
export function validateBands(bands: BandDraft[], scale: number): Record<string, BandError> {
  const out: Record<string, BandError> = {};
  const range = { min: 0, max: scale };
  let prevTo: number | null = 0;          // en centésimas; nulo si el anterior no se pudo leer (no se puede decir dónde empieza este)
  bands.forEach((b, i) => {
    const from = parseDecimal(b.from, range);
    const to = parseDecimal(b.to, range);
    const f = from.kind === 'value' ? from.cents : null;
    const tc = to.kind === 'value' ? to.cents : null;
    if (f === null) out[`${i}.from`] = { reason: 'invalid' };
    else if (i === 0 && f !== 0) out[`${i}.from`] = { reason: 'must_start_at_zero' };
    else if (i > 0 && prevTo !== null && f !== prevTo + 1) out[`${i}.from`] = { reason: f < prevTo + 1 ? 'overlap' : 'gap', expected: (prevTo + 1) / 100 };
    if (tc === null) out[`${i}.to`] = { reason: 'invalid' };
    else if (f !== null && tc < f) out[`${i}.to`] = { reason: 'before_from' };
    else if (i === bands.length - 1 && tc !== scale * 100) out[`${i}.to`] = { reason: 'must_end_at_scale' };
    const label = b.label.trim();
    if (label.length === 0 || [...label].length > MAX_LABEL) out[`${i}.label`] = { reason: 'label' };
    prevTo = tc;
  });
  return out;
}

/** Los errores de un 422 del servidor con la misma forma: `bands[1].from` → `1.from`; los de la escala y la mínima, aparte. */
function serverProblems(e: unknown): { bands: Record<string, BandError>; passing: boolean; scale: boolean; tooMany: boolean } {
  const out = { bands: {} as Record<string, BandError>, passing: false, scale: false, tooMany: false };
  for (const p of fieldProblems(e)) {
    const m = /^bands\[(\d+)\]\.(from|to|label)$/.exec(String(p.field));
    if (m) out.bands[`${m[1]}.${m[2]}`] = { reason: m[2] === 'label' ? 'label' : p.reason };
    else if (p.field === 'bands') out.tooMany = true;
    else if (baseField(String(p.field)) === 'passing') out.passing = true;
    else if (p.field === 'scale') out.scale = true;
  }
  return out;
}

const BAND_REASONS = new Set(['must_start_at_zero', 'gap', 'overlap', 'gap_or_overlap', 'must_end_at_scale', 'before_from', 'label', 'too_many', 'invalid']);

/**
 * «Esquema de calificación» de la institución: escala (10 o 100), nota mínima (mayor que 0 y como mucho la escala, 2 decimales; vacía = la
 * de la escala), si cada curso puede cambiarlas y las equivalencias cualitativas, que cubren toda la escala sin huecos ni solapes. Se
 * comprueba aquí con las mismas reglas que el servidor (que sigue decidiendo: su 422 va a su campo) y se manda el reemplazo completo.
 */
export function SchemeForm({ initial }: { initial: GradingScheme }) {
  const t = useTranslations('gradebook.scheme');
  const tg = useTranslations('gradebook');
  const locale = useLocale();
  const { toast } = useToast();
  const uid = useId();
  const save = useSaveGradingScheme();
  const nextKey = useRef(initial.bands.length);
  const [scale, setScale] = useState(initial.scale);
  const [passing, setPassing] = useState(formatDecimal(initial.passing, locale));
  const [override, setOverride] = useState(initial.courseMayOverride);
  const [bands, setBands] = useState<BandDraft[]>(() => initial.bands.map((b, key) => ({ key, from: formatDecimal(b.from, locale), to: formatDecimal(b.to, locale), label: b.label })));
  // Los errores se muestran tras el primer intento de guardar y desde entonces siguen lo que se escribe; los del servidor, hasta que se edita.
  const [attempted, setAttempted] = useState(false);
  const [server, setServer] = useState<ReturnType<typeof serverProblems> | null>(null);
  const [error, setError] = useState<string | null>(null);

  const passingParsed = parseDecimal(passing, { min: 0, max: scale, minExclusive: true });
  const local = validateBands(bands, scale);
  const bandErrors = attempted ? { ...local, ...server?.bands } : (server?.bands ?? {});
  const passingError = (attempted && passingParsed.kind === 'error') || server?.passing ? t('passingRange', { max: scale }) : null;
  const tooMany = bands.length > MAX_BANDS || !!server?.tooMany;

  const edited = () => { setServer(null); setError(null); };
  const setBand = (key: number, patch: Partial<BandDraft>) => { edited(); setBands((old) => old.map((b) => (b.key === key ? { ...b, ...patch } : b))); };
  const addBand = () => {
    edited();
    const last = bands.at(-1);
    const lastTo = last ? parseDecimal(last.to, { min: 0, max: scale }) : null;
    const from = lastTo?.kind === 'value' ? Math.min(lastTo.cents + 1, scale * 100) / 100 : 0;
    setBands((old) => [...old, { key: nextKey.current++, from: formatDecimal(from, locale), to: formatDecimal(scale, locale), label: '' }]);
  };
  const bandMessage = (e: BandError | undefined) => {
    if (!e) return null;
    const reason = BAND_REASONS.has(e.reason) ? e.reason : 'invalid';
    return t(`bandErrors.${reason}` as 'bandErrors.invalid', { scale, expected: e.expected === undefined ? '' : formatPoints(e.expected, locale) });
  };

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setAttempted(true);
    setError(null);
    setServer(null);
    if (passingParsed.kind === 'error' || Object.keys(local).length > 0 || bands.length > MAX_BANDS) { setError(t('fixErrors')); return; }
    const payload: Band[] = bands.map((b) => ({
      from: (parseDecimal(b.from, { min: 0, max: scale }) as { cents: number }).cents / 100,
      to: (parseDecimal(b.to, { min: 0, max: scale }) as { cents: number }).cents / 100,
      label: b.label.trim(),
    }));
    try {
      await save.mutateAsync({ scale, passing: passingParsed.kind === 'value' ? passingParsed.cents / 100 : null, courseMayOverride: override, bands: payload });
      toast({ title: t('saved'), tone: 'success' });
    } catch (err) {
      const found = serverProblems(err);
      setServer(found);
      setError(fieldProblems(err).length > 0 ? t('fixErrors') : tg(errorKey(err) as 'errors.generic'));
    }
  };

  const id = (f: string) => `${uid}-${f}`;
  return (
    <section aria-labelledby={id('title')} className="grid gap-6 rounded-lg border border-border-subtle bg-bg-surface p-7">
      <div className="grid gap-2">
        <h2 id={id('title')} className="text-lg font-semibold text-fg-primary">{t('title')}</h2>
        <p className="text-sm text-fg-muted">{t('intro')}</p>
      </div>
      <form onSubmit={submit} noValidate className="grid gap-7">
        {error ? <Alert tone="danger">{error}</Alert> : null}
        <div className="grid gap-6 sm:grid-cols-2">
          <Field htmlFor={id('scale')} label={t('scale')} error={server?.scale ? tg('structure.scale.scaleInvalid') : null}>
            <select id={id('scale')} value={String(scale)} className={cn(inputClassName, 'pr-5')} onChange={(e) => { edited(); setScale(Number(e.target.value)); }}>
              <option value="10">{t('over', { scale: 10 })}</option>
              <option value="100">{t('over', { scale: 100 })}</option>
            </select>
          </Field>
          <Field htmlFor={id('passing')} label={t('passing')} error={passingError}
            help={t('passingHelp', { passing: formatPoints(defaultPassing(scale), locale), scale })}>
            <Input id={id('passing')} inputMode="decimal" autoComplete="off" value={passing} invalid={!!passingError} onChange={(e) => { edited(); setPassing(e.target.value); }} />
          </Field>
        </div>
        <Switch id={id('override')} checked={override} onCheckedChange={(v) => { edited(); setOverride(v); }} label={t('override')} />
        <fieldset className="grid gap-5">
          <legend className="text-base font-semibold text-fg-primary">{t('bands')}</legend>
          <p className="text-sm text-fg-muted">{t('bandsHelp', { scale })}</p>
          {tooMany ? <p className="text-sm font-medium text-status-danger-fg">{t('bandErrors.too_many')}</p> : null}
          <ol className="grid gap-5">
            {bands.map((b, i) => {
              const n = i + 1;
              const f = (name: 'from' | 'to' | 'label') => id(`band-${b.key}-${name}`);
              const err = (name: 'from' | 'to' | 'label') => bandMessage(bandErrors[`${i}.${name}`]);
              return (
                <li key={b.key}>
                  <fieldset className="grid gap-4 rounded-md border border-border-subtle p-5 sm:grid-cols-[8rem_8rem_minmax(0,1fr)_auto] sm:items-start">
                    <legend className="px-2 text-sm font-medium text-fg-default">{t('bandN', { n })}</legend>
                    <Field htmlFor={f('from')} label={t('from')} error={err('from')}>
                      <Input id={f('from')} inputMode="decimal" autoComplete="off" value={b.from} invalid={!!err('from')} onChange={(e) => setBand(b.key, { from: e.target.value })} />
                    </Field>
                    <Field htmlFor={f('to')} label={t('to')} error={err('to')}>
                      <Input id={f('to')} inputMode="decimal" autoComplete="off" value={b.to} invalid={!!err('to')} onChange={(e) => setBand(b.key, { to: e.target.value })} />
                    </Field>
                    <Field htmlFor={f('label')} label={t('label')} error={err('label')}>
                      <Input id={f('label')} autoComplete="off" maxLength={MAX_LABEL} value={b.label} invalid={!!err('label')} onChange={(e) => setBand(b.key, { label: e.target.value })} />
                    </Field>
                    <IconButton label={t('removeBand', { n })} variant="ghost" className="sm:mt-8" onClick={() => { edited(); setBands((old) => old.filter((x) => x.key !== b.key)); }}>
                      <Trash2 aria-hidden />
                    </IconButton>
                  </fieldset>
                </li>
              );
            })}
          </ol>
          <div><Button variant="secondary" onClick={addBand} disabled={bands.length >= MAX_BANDS}>{t('addBand')}</Button></div>
        </fieldset>
        <div><Button type="submit" loading={save.isPending}>{t('save')}</Button></div>
      </form>
    </section>
  );
}
