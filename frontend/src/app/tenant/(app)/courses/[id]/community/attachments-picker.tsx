'use client';
import { X } from 'lucide-react';
import { useState } from 'react';
import { useTranslations } from 'next-intl';
import { IconButton, ProgressBar } from '@/components/ui';
import { MAX_ATTACHMENTS, checkAttachment } from '@/lib/community/attachments';
import { formatBytes } from '@/lib/utils/datetime';

export interface PickedAttachment { key: string; file: File; state: 'queued' | 'uploading' | 'done' | 'failed'; progress: number; assetId?: string }

let seq = 0;
export const newAttachmentKey = () => `att-${(seq += 1)}`;

/**
 * Reglas de la selección de adjuntos (≤ 5; png/jpeg/webp/gif/pdf/txt; ≤ 10 MiB; sin vídeo). Controlado: el botón vive en el compositor
 * y la subida la dirige quien publica. `add` devuelve el aviso del primer archivo rechazado (o `null`).
 */
export function useAttachmentPicker(items: PickedAttachment[], onChange: (items: PickedAttachment[]) => void) {
  const t = useTranslations('community.form');
  const [error, setError] = useState<string | null>(null);
  const add = (files: File[]) => {
    const next = [...items];
    let problem: string | null = null;
    for (const file of files) {
      if (next.length >= MAX_ATTACHMENTS) { problem ??= t('attachmentTooMany', { max: MAX_ATTACHMENTS }); continue; }
      const invalid = checkAttachment(file);
      if (invalid) { problem ??= t(invalid === 'type' ? 'attachmentType' : 'attachmentSize', { name: file.name }); continue; }
      next.push({ key: newAttachmentKey(), file, state: 'queued', progress: 0 });
    }
    setError(problem);
    if (next.length !== items.length) onChange(next);
  };
  return { add, error };
}

/** Archivos elegidos, con su progreso de subida y un botón para quitar cada uno. */
export function AttachmentList({ items, onChange, disabled }: { items: PickedAttachment[]; onChange: (items: PickedAttachment[]) => void; disabled?: boolean }) {
  const t = useTranslations('community.form');
  if (items.length === 0) return null;
  return (
    <ul className="grid gap-3">
      {items.map((it) => (
        <li key={it.key} className="flex items-center gap-4 rounded-md border border-border-subtle bg-bg-surface px-5 py-3">
          <div className="grid min-w-0 flex-1 gap-1">
            <span className="truncate text-sm font-medium text-fg-primary">{it.file.name}</span>
            <span className="text-xs text-fg-muted">{formatBytes(it.file.size)}{it.state === 'done' ? ` · ${t('attachmentUploaded')}` : ''}</span>
            {it.state === 'uploading' ? <ProgressBar value={it.progress} label={t('attachmentProgress', { name: it.file.name })} showValue /> : null}
            {it.state === 'failed' ? <span className="text-xs text-status-danger-fg">{t('attachmentFailed')}</span> : null}
          </div>
          <IconButton label={`${t('removeAttachment')}: ${it.file.name}`} variant="ghost" size="sm" disabled={disabled} onClick={() => onChange(items.filter((x) => x.key !== it.key))}>
            <X className="size-icon" aria-hidden strokeWidth={1.75} />
          </IconButton>
        </li>
      ))}
    </ul>
  );
}
