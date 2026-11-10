'use client';
import { Pencil } from 'lucide-react';
import { useEffect, useId, useRef, useState, type KeyboardEvent } from 'react';
import { cn } from '@/lib/utils/cn';
import { inputClassName } from './input';

export interface InlineEditableTextProps {
  value: string;
  onSave: (next: string) => void | Promise<void>;
  /** Nombre accesible del botón; debe contener el texto visible (WCAG 2.5.3), p. ej. «Renombrar «Unidad 1»». */
  editLabel: string;
  inputLabel: string;
  /** Anuncio y texto visible mientras se guarda («Guardando…»). */
  savingLabel: string;
  /** Mensaje cuando `onSave` falla (obligatorio: un fallo nunca queda mudo; `role="alert"` y describe el campo). */
  errorLabel: string;
  maxLength?: number;
  disabled?: boolean;
  className?: string;
  textClassName?: string;
}

/**
 * Renombrar en línea (spec §6): clic → campo; Enter o perder el foco guarda, Escape cancela.
 * Mientras guarda el campo es `readOnly` (nunca `disabled`, que perdería el foco); si `onSave` falla
 * se conserva lo escrito, el foco y se muestra el error para reintentar (Enter) o cancelar (Escape).
 */
export function InlineEditableText({ value, onSave, editLabel, inputLabel, savingLabel, errorLabel, maxLength = 255, disabled, className, textClassName }: InlineEditableTextProps) {
  const [editing, setEditing] = useState(false);
  const [draft, setDraft] = useState(value);
  const [saving, setSaving] = useState(false);
  const [failed, setFailed] = useState(false);
  const input = useRef<HTMLInputElement>(null);
  const trigger = useRef<HTMLButtonElement>(null);
  const finishing = useRef(false);
  const returnFocus = useRef(false);
  const failedDraft = useRef<string | null>(null);
  const errorId = useId();

  useEffect(() => {
    if (editing) { input.current?.focus(); input.current?.select(); }
    else if (returnFocus.current) { returnFocus.current = false; trigger.current?.focus(); }
  }, [editing]);

  const start = () => {
    if (disabled) return;
    finishing.current = false;
    failedDraft.current = null;
    setFailed(false);
    setDraft(value);
    setEditing(true);
  };

  const finish = async (commit: boolean, restoreFocus: boolean) => {
    if (finishing.current) return;
    const next = draft.trim();
    if (commit && next === failedDraft.current) return; // perder el foco no repite un guardado que ya falló
    finishing.current = true;
    if (!commit || !next || next === value) {
      returnFocus.current = restoreFocus;
      setFailed(false);
      setEditing(false);
      return;
    }
    setFailed(false);
    setSaving(true);
    try {
      await onSave(next);
      returnFocus.current = restoreFocus;
      setEditing(false);
    } catch {
      finishing.current = false;
      failedDraft.current = next;
      setFailed(true);
    } finally {
      setSaving(false);
    }
  };

  const onKeyDown = (e: KeyboardEvent<HTMLInputElement>) => {
    if (e.key === 'Enter') {
      if (e.nativeEvent.isComposing) return; // IME: Enter confirma la composición, no guarda
      e.preventDefault();
      failedDraft.current = null;
      void finish(true, true);
    } else if (e.key === 'Escape') { e.preventDefault(); e.stopPropagation(); void finish(false, true); }
  };

  if (editing) {
    return (
      <div className={cn('grid min-w-0 gap-2', className)}>
        <input ref={input} aria-label={inputLabel} value={draft} maxLength={maxLength} readOnly={saving} aria-busy={saving}
          aria-invalid={failed || undefined} aria-describedby={failed ? errorId : undefined}
          onChange={(e) => { failedDraft.current = null; setDraft(e.target.value); }} onKeyDown={onKeyDown} onBlur={() => void finish(true, false)}
          className={cn(inputClassName, 'min-h-control-sm')} />
        <p role="status" className={cn('text-xs text-fg-muted', !saving && 'sr-only')}>{saving ? savingLabel : null}</p>
        {failed ? <p id={errorId} role="alert" className="text-xs text-status-danger-fg">{errorLabel}</p> : null}
      </div>
    );
  }
  return (
    <button ref={trigger} type="button" onClick={start} disabled={disabled} aria-label={editLabel} title={editLabel}
      className={cn('group inline-flex min-h-control-sm min-w-0 max-w-full items-center gap-3 rounded-sm text-left text-fg-primary transition-colors duration-150 hover:text-fg-link focus-visible:focus-ring disabled:cursor-default disabled:hover:text-fg-primary', className)}>
      <span className={cn('truncate', textClassName)}>{value}</span>
      {disabled ? null : <Pencil aria-hidden strokeWidth={1.75} className="size-icon-sm shrink-0 text-fg-subtle opacity-0 transition-opacity duration-150 group-hover:opacity-100 group-focus-visible:opacity-100 [@media(hover:none)]:opacity-100 motion-reduce:transition-none" />}
    </button>
  );
}
