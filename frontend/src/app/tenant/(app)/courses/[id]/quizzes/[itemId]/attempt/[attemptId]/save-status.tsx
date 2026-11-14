'use client';
import { AlertTriangle, CheckCircle2, CloudOff, Loader2 } from 'lucide-react';
import { useTranslations } from 'next-intl';
import type { AutosaveStatus } from '@/lib/quiz/autosave';
import { cn } from '@/lib/utils/cn';

export type SaveState = 'idle' | 'pending' | 'saved' | 'unsaved' | 'error';

/** El estado de todo el intento a partir del de cada pregunta: lo que no se guardó manda sobre lo que se está guardando. */
export function saveStateOf(statuses: Record<number, AutosaveStatus>): SaveState {
  const all = Object.values(statuses);
  if (all.includes('unsaved')) return 'unsaved';
  if (all.includes('error')) return 'error';
  if (all.includes('pending') || all.includes('saving')) return 'pending';
  return all.includes('saved') ? 'saved' : 'idle';
}

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;

/**
 * Estado del guardado, con texto (no solo color ni icono). El texto visible no es una región viva (cambiaría con cada tecla); lo que
 * requiere atención («Sin guardar», un error) se anuncia aparte en una región `status` que siempre está montada.
 */
export function SaveStatus({ state }: { state: SaveState }) {
  const t = useTranslations('quiz.attempt.save');
  const problem = state === 'unsaved' || state === 'error';
  return (
    <div className="grid gap-1 text-sm">
      <p className={cn('flex items-center gap-2', problem ? 'font-medium text-status-warning-fg' : 'text-fg-muted')}>
        {state === 'pending' ? <Loader2 {...ICON} className="size-icon-sm animate-spin motion-reduce:animate-none" /> : null}
        {state === 'saved' ? <CheckCircle2 {...ICON} className="size-icon-sm text-status-success-fg" /> : null}
        {state === 'unsaved' ? <CloudOff {...ICON} className="size-icon-sm" /> : null}
        {state === 'error' ? <AlertTriangle {...ICON} className="size-icon-sm" /> : null}
        <span>{t(state === 'error' ? 'unsaved' : state)}</span>
      </p>
      {problem ? <p className="text-xs text-fg-muted">{t(state === 'error' ? 'error' : 'unsavedDetail')}</p> : null}
      <p role="status" className="sr-only">{problem ? `${t('unsaved')}. ${t(state === 'error' ? 'error' : 'unsavedDetail')}` : ''}</p>
    </div>
  );
}
