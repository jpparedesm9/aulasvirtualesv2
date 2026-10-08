'use client';
import { Pause, Play, RotateCcw, X } from 'lucide-react';
import { cn } from '@/lib/utils/cn';
import { IconButton } from './icon-button';
import { ProgressBar } from './progress-bar';

export type UploadRowState = 'queued' | 'uploading' | 'paused' | 'processing' | 'done' | 'failed' | 'canceled';
export interface UploadRowLabels { state: string; progress: string; pause: string; resume: string; retry: string; cancel: string; dismiss?: string }
export interface UploadRowProps {
  name: string;
  state: UploadRowState;
  /** 0..1 */
  progress: number;
  labels: UploadRowLabels;
  /** Error o aviso (fallo de la subida, o «se dejó de seguir el procesamiento» en `processing`); se anuncia junto con el estado. */
  error?: string;
  onPause?: () => void;
  onResume?: () => void;
  onRetry?: () => void;
  onCancel?: () => void;
  /** «Descartar» en `processing`: deja de seguir la subida sin borrar nada (nunca «Cancelar»: el vídeo ya está subido). */
  onDismiss?: () => void;
  className?: string;
}

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;
/** Cancelar de verdad solo antes de que los bytes lleguen al proveedor; en `processing` quitar el vídeo es «Eliminar» (con confirmación). */
const ACTIVE: ReadonlySet<UploadRowState> = new Set(['queued', 'uploading', 'paused']);

/** Una subida: nombre, estado (se anuncia solo al cambiar; el porcentaje va en la barra) y pausar/reanudar/reintentar/cancelar/descartar según el estado. */
export function UploadRow({ name, state, progress, labels, error, onPause, onResume, onRetry, onCancel, onDismiss, className }: UploadRowProps) {
  const percent = Math.round(Math.max(0, Math.min(1, progress)) * 100);
  const showBar = state === 'queued' || state === 'uploading' || state === 'paused';
  const tone = state === 'failed' ? 'text-status-danger-fg' : 'text-fg-muted';
  return (
    <div data-state={state} className={cn('grid gap-2 rounded-lg border border-border-subtle bg-bg-surface px-4 py-3',
      'animate-in fade-in-0 slide-in-from-bottom-1 duration-200 ease-out motion-reduce:animate-none', className)}>
      <div className="flex items-center gap-4">
        <div className="grid min-w-0 flex-1 gap-1">
          <span className="truncate text-sm font-medium text-fg-primary">{name}</span>
          <div role="status" className={cn('grid gap-1 text-xs', tone)}>
            <span>{labels.state}</span>
            {error ? <span>{error}</span> : null}
          </div>
        </div>
        {/* Pausar y Reanudar son el mismo botón (cambia etiqueta e icono): el foco no se pierde al alternar. */}
        {state === 'uploading' && onPause ? <IconButton key="toggle" label={labels.pause} variant="ghost" onClick={onPause}><Pause {...ICON} /></IconButton>
          : state === 'paused' && onResume ? <IconButton key="toggle" label={labels.resume} variant="ghost" onClick={onResume}><Play {...ICON} /></IconButton> : null}
        {state === 'failed' && onRetry ? <IconButton label={labels.retry} variant="ghost" onClick={onRetry}><RotateCcw {...ICON} /></IconButton> : null}
        {ACTIVE.has(state) && onCancel ? <IconButton label={labels.cancel} variant="ghost" onClick={onCancel}><X {...ICON} /></IconButton> : null}
        {state === 'processing' && onDismiss && labels.dismiss ? <IconButton label={labels.dismiss} variant="ghost" onClick={onDismiss}><X {...ICON} /></IconButton> : null}
      </div>
      {showBar ? <ProgressBar value={percent} label={labels.progress} showValue /> : null}
    </div>
  );
}
