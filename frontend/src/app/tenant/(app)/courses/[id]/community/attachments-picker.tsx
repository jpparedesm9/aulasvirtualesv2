'use client';
import { Paperclip, X } from 'lucide-react';
import { useRef, useState } from 'react';
import { useTranslations } from 'next-intl';
import { Button, IconButton, ProgressBar } from '@/components/ui';
import { ATTACHMENT_ACCEPT } from '@/lib/community/constants';
import { MAX_ATTACHMENTS, checkAttachment } from '@/lib/community/attachments';
import { formatBytes } from '@/lib/utils/datetime';

export interface PickedAttachment { key: string; file: File; state: 'queued' | 'uploading' | 'done' | 'failed'; progress: number; assetId?: string }

let seq = 0;
export const newAttachmentKey = () => `att-${(seq += 1)}`;

/** Selección de adjuntos (≤ 5; png/jpeg/webp/gif/pdf/txt; ≤ 10 MiB; sin vídeo). Controlado: la subida la dirige quien publica. */
export function AttachmentsPicker({ items, onChange, disabled }: { items: PickedAttachment[]; onChange: (items: PickedAttachment[]) => void; disabled?: boolean }) {
  const t = useTranslations('community.form');
  const input = useRef<HTMLInputElement>(null);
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

  return (
    <div className="grid gap-4">
      <div className="flex flex-wrap items-center gap-4">
        <Button variant="secondary" size="sm" leading={<Paperclip className="size-icon" aria-hidden strokeWidth={1.75} />} disabled={disabled} onClick={() => input.current?.click()}>{t('attachFile')}</Button>
        <p id="attachments-help" className="text-xs text-fg-muted">{t('attachmentsHelp', { max: MAX_ATTACHMENTS })}</p>
      </div>
      <input ref={input} type="file" multiple hidden accept={ATTACHMENT_ACCEPT} aria-label={t('attachments')} tabIndex={-1}
        onChange={(e) => { add(Array.from(e.target.files ?? [])); e.target.value = ''; }} />
      {error ? <p role="alert" className="text-sm text-status-danger-fg">{error}</p> : null}
      {items.length > 0 ? (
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
      ) : null}
    </div>
  );
}
