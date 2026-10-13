'use client';
import { useState } from 'react';
import type { MaterialItemDto } from '@/lib/api/types';
import { isHttpsUrl } from '@/components/ui/video-frame';
import { cn } from '@/lib/utils/cn';
import { formatDuration, KIND_ICONS } from './item-meta';

/**
 * Miniatura 16:9 del ítem: la del vídeo (YouTube/Bunny) si es https y carga; si no, un marcador con el icono del tipo.
 * Decorativa (`alt=""`): el título está en la fila. La duración solo aplica a vídeos con duración conocida.
 */
export function ItemThumb({ item, className }: { item: MaterialItemDto; className?: string }) {
  const [failed, setFailed] = useState(false);
  const url = item.video?.thumbnailUrl ?? null;
  const showImage = !!url && !failed && isHttpsUrl(url);
  const Icon = KIND_ICONS[item.kind];
  const duration = item.video?.durationSeconds ? formatDuration(item.video.durationSeconds) : null;
  return (
    <span className={cn('relative inline-flex aspect-video w-24 shrink-0 items-center justify-center overflow-hidden rounded-md bg-fill-subtle text-fg-muted', className)}>
      {showImage
        ? <img src={url} alt="" loading="lazy" onError={() => setFailed(true)} className="size-full object-cover" />
        : <Icon aria-hidden strokeWidth={1.75} className="size-icon" />}
      {duration ? <span aria-hidden className="absolute bottom-0.5 right-0.5 rounded bg-black/70 px-1 text-[0.6875rem] tabular-nums text-white">{duration}</span> : null}
    </span>
  );
}
