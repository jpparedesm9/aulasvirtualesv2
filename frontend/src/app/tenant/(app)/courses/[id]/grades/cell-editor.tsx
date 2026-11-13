'use client';
import { useLocale, useTranslations } from 'next-intl';
import { useEffect, useId, useRef, useState, type KeyboardEvent } from 'react';
import { cellErrorKey } from '@/lib/gradebook/errors';
import { formatPoints, parsePoints } from '@/lib/gradebook/format';
import type { GridCell, GridColumn } from '@/lib/gradebook/types';
import { cn } from '@/lib/utils/cn';

export type CellInput = { points: number | null } | { label: string | null };
/** Adónde va el foco tras confirmar: Intro baja, Tab avanza, Mayús+Tab retrocede; `null` (perder el foco) no lo mueve. */
export type Move = 'down' | 'next' | 'prev' | null;
/** Un error para la celda: el motivo del cliente o del 422 del servidor (`above_max` con su `max`). */
export interface SubmitError { reason: string; max?: number }

const control = 'h-9 w-full min-w-[5.5rem] rounded-sm border bg-bg-surface px-3 text-sm text-fg-primary focus-visible:focus-ring';

/**
 * Editor en la celda de un ítem manual (número) o cualitativo (etiqueta). Intro confirma, Tab confirma y avanza, Esc cancela; perder el foco
 * confirma si cambió algo. Valida en el cliente con las reglas del servidor (2 decimales, 0..máximo) y muestra el error que devuelva
 * `onSubmit` (p. ej. el 422 del servidor). `onSubmit(undefined, …)`: no cambió nada (no se escribe).
 */
export function CellEditor({ column, cell, label, onSubmit, onCancel }: {
  column: GridColumn; cell: GridCell | undefined; label: string;
  onSubmit: (value: CellInput | undefined, move: Move) => Promise<SubmitError | null>; onCancel: () => void;
}) {
  const t = useTranslations('gradebook');
  const locale = useLocale();
  const errorId = useId();
  const qualitative = column.source === 'QUALITATIVE';
  const initial = qualitative ? (cell?.label ?? '') : cell?.points !== null && cell?.points !== undefined ? formatPoints(cell.points, locale) : '';
  const [text, setText] = useState(initial);
  const [error, setError] = useState<SubmitError | null>(null);
  const [busy, setBusy] = useState(false);
  const ref = useRef<HTMLInputElement & HTMLSelectElement>(null);
  /** Evita un segundo envío al perder el foco cuando ya se confirmó o canceló con el teclado. */
  const settled = useRef(false);

  useEffect(() => { ref.current?.focus(); if (!qualitative) ref.current?.select(); }, [qualitative]);

  const submit = async (move: Move) => {
    if (busy || settled.current) return;
    let value: CellInput | undefined;
    if (qualitative) {
      value = text === initial ? undefined : { label: text || null };
    } else {
      const parsed = parsePoints(text, column.maxPoints);
      if (parsed.kind === 'error') { setError({ reason: parsed.reason, max: column.maxPoints ?? undefined }); ref.current?.focus(); return; }
      const points = parsed.kind === 'value' ? parsed.value : null;
      const before = cell?.points ?? null;
      value = points === before && (points !== null || initial === '') ? undefined : { points };
    }
    setBusy(true);
    settled.current = true;
    const result = await onSubmit(value, move);
    setBusy(false);
    if (result) { settled.current = false; setError(result); ref.current?.focus(); }
  };
  const cancel = () => { settled.current = true; onCancel(); };

  const onKeyDown = (e: KeyboardEvent<HTMLElement>) => {
    if (e.key === 'Enter') { e.preventDefault(); void submit('down'); }
    else if (e.key === 'Tab') { e.preventDefault(); void submit(e.shiftKey ? 'prev' : 'next'); }
    else if (e.key === 'Escape') { e.preventDefault(); cancel(); }
  };
  const onBlur = () => { if (!settled.current && text !== initial) void submit(null); };

  const message = error ? t(cellErrorKey(error.reason) as 'cellErrors.invalid', { max: formatPoints(error.max ?? column.maxPoints ?? 0, locale) }) : null;
  const common = {
    'aria-label': label, 'aria-invalid': error ? true : undefined, 'aria-describedby': error ? errorId : undefined,
    'aria-busy': busy || undefined, onKeyDown, onBlur, className: cn(control, error ? 'border-status-danger' : 'border-border-default'),
  };
  return (
    <div className="grid gap-1">
      {qualitative ? (
        <select ref={ref} value={text} onChange={(e) => { settled.current = false; setText(e.target.value); setError(null); }} {...common}>
          <option value="">{t('noLabel')}</option>
          {(column.labels ?? []).map((l) => <option key={l} value={l}>{l}</option>)}
        </select>
      ) : (
        <input ref={ref} type="text" inputMode="decimal" autoComplete="off" value={text} onChange={(e) => { settled.current = false; setText(e.target.value); setError(null); }} {...common} />
      )}
      {message ? <p id={errorId} className="max-w-[12rem] whitespace-normal text-xs text-status-danger-fg">{message}</p> : null}
    </div>
  );
}
