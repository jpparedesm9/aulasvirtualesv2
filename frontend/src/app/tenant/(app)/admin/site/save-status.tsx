'use client';
import { AlertCircle, AlertTriangle, Check, CloudOff, Pencil } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { Button, Spinner } from '@/components/ui';
import { cn } from '@/lib/utils/cn';
import type { AutosaveStatus } from './use-autosave';

const PROBLEMS: readonly AutosaveStatus[] = ['invalid', 'error', 'offline', 'conflict'];

const ICONS = {
  saved: Check, pending: Pencil, invalid: AlertTriangle, error: AlertCircle, offline: CloudOff, conflict: AlertTriangle,
} as const;

const TONES: Record<AutosaveStatus, string> = {
  saved: 'text-status-success-fg', saving: 'text-fg-muted', pending: 'text-fg-muted',
  invalid: 'text-status-warning-fg', error: 'text-status-danger-fg', offline: 'text-status-warning-fg', conflict: 'text-status-danger-fg',
};

export interface SaveStatusProps {
  status: AutosaveStatus;
  /** Detalle que acompaña al estado: el rechazo del servidor (error) o el problema del documento (invalid). */
  detail?: string | null;
  onRetry: () => void;
  onResolve: () => void;
}

/**
 * Estado del guardado en la barra del editor. El texto visible cambia en cada paso, pero la región en vivo solo anuncia las transiciones
 * que importan: un problema (sin guardar por errores, fallo, sin conexión, conflicto) y su recuperación. «Guardando…» y «Guardado» tras
 * cada ráfaga de escritura no se leen.
 */
export function SaveStatus({ status, detail, onRetry, onResolve }: SaveStatusProps) {
  const t = useTranslations('admin.site.save');
  const text = t(status) + (detail && (status === 'error' || status === 'invalid') ? `: ${detail}` : '');
  // Se ajusta durante el render (sin efecto): solo un problema o su recuperación cambian lo que se anuncia.
  const problem = PROBLEMS.includes(status);
  const [spoken, setSpoken] = useState({ text: problem ? text : '', hadProblem: problem });
  let next = spoken;
  if (problem && (spoken.text !== text || !spoken.hadProblem)) next = { text, hadProblem: true };
  else if (status === 'saved' && spoken.hadProblem) next = { text, hadProblem: false };
  if (next !== spoken) setSpoken(next);
  const Icon = status === 'saving' ? null : ICONS[status];
  return (
    <div data-save-status={status} className="flex items-center gap-3 text-sm">
      <span className={cn('inline-flex items-center gap-2', TONES[status])}>
        {Icon ? <Icon aria-hidden strokeWidth={1.75} className="size-icon" /> : <Spinner />}
        <span>{text}</span>
      </span>
      {status === 'error' || status === 'offline' ? <Button variant="ghost" size="sm" onClick={onRetry}>{t('retry')}</Button> : null}
      {status === 'conflict' ? <Button variant="ghost" size="sm" onClick={onResolve}>{t('resolve')}</Button> : null}
      <p role="status" className="sr-only">{spoken.text}</p>
    </div>
  );
}
