'use client';
import { useFormatter, useLocale, useTranslations } from 'next-intl';
import { useState } from 'react';
import { Button, Field, FormMessage, Select, Textarea } from '@/components/ui';
import { FRACTIONS, LIMITS } from '@/lib/quiz/question-form';
import { Markdown } from '@/lib/site/markdown';

/** Piezas comunes del editor de preguntas: el texto con Markdown y su vista previa, y la lista de puntuaciones de Moodle. */

/**
 * Texto con el subconjunto Markdown de la plataforma (párrafos, **negrita**, *cursiva*, listas con `-` y enlaces) y una vista previa
 * pintada con el mismo `Markdown` que lo mostrará en el intento. La vista previa se abre y se cierra con un botón (`aria-expanded`).
 */
export function MarkdownField({ id, label, previewLabel, value, onChange, error, help, max, rows = 4 }: {
  id: string; label: string; previewLabel: string; value: string; onChange: (v: string) => void; error?: string; help?: string; max: number; rows?: number;
}) {
  const t = useTranslations('quiz.bank.editor');
  const locale = useLocale();
  const [preview, setPreview] = useState(false);
  return (
    <div className="grid gap-3">
      <Field htmlFor={id} label={label} help={help ?? t('markdownHelp')} error={error}>
        <Textarea id={id} rows={rows} value={value} maxLength={max} invalid={!!error} onChange={(e) => onChange(e.target.value)} />
      </Field>
      <div>
        <Button type="button" variant="ghost" size="sm" aria-expanded={preview} aria-controls={`${id}-preview`} onClick={() => setPreview((p) => !p)}>{previewLabel}</Button>
      </div>
      {preview ? (
        <div id={`${id}-preview`} role="region" aria-label={previewLabel} className="rounded-lg border border-border-subtle bg-bg-sunken p-6 text-sm text-fg-default">
          {value.trim() ? <Markdown source={value} locale={locale} /> : <p className="text-fg-muted">{t('previewEmpty')}</p>}
        </div>
      ) : null}
    </div>
  );
}

/** Retroalimentación corta de una fila (opción, respuesta): Markdown sin vista previa propia. */
export function FeedbackField({ id, label, ariaLabel, value, onChange, error }: { id: string; label: string; ariaLabel: string; value: string; onChange: (v: string) => void; error?: string }) {
  return (
    <Field htmlFor={id} label={label} error={error}>
      <Textarea id={id} aria-label={ariaLabel} rows={2} value={value} maxLength={LIMITS.markdown} invalid={!!error} onChange={(e) => onChange(e.target.value)} />
    </Field>
  );
}

/** Puntuación de una fila: los valores de Moodle (y el actual si viene de una importación con otro valor). */
export function FractionSelect({ id, label, ariaLabel, value, onChange }: { id: string; label: string; ariaLabel: string; value: number; onChange: (v: number) => void }) {
  const t = useTranslations('quiz.bank.editor');
  const f = useFormatter();
  const values = FRACTIONS.some((x) => Math.abs(x - value) < 1e-9) ? FRACTIONS : [...FRACTIONS, value].sort((a, b) => b - a);
  const options = values.map((v) => ({ value: String(v), label: t('fractionValue', { value: f.number(v * 100, { maximumFractionDigits: 5 }) }) }));
  const current = values.find((x) => Math.abs(x - value) < 1e-9)!;
  return (
    <Field htmlFor={id} label={label}>
      <Select id={id} aria-label={ariaLabel} value={String(current)} options={options} onValueChange={(v) => onChange(Number(v))} />
    </Field>
  );
}

/** Mensaje de error de un grupo (las opciones, las respuestas): se anuncia y queda junto a su lista. */
export function GroupError({ id, message }: { id: string; message?: string }) {
  return message ? <FormMessage id={id} tone="error">{message}</FormMessage> : null;
}
