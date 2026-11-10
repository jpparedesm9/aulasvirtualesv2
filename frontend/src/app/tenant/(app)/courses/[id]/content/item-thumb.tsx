'use client';
import { useRef, useState } from 'react';
import { useDataSaver } from '@/components/app/data-saver';
import type { MaterialItemDto } from '@/lib/api/types';
import { isHttpsUrl } from '@/components/ui/video-frame';
import { usePosters } from '@/lib/material/posters';
import { cn } from '@/lib/utils/cn';
import { formatDuration, KIND_ICONS } from './item-meta';

/**
 * Miniatura 16:9 del ítem: la del vídeo (YouTube/Bunny) si es https y carga; si no, un marcador con el icono del tipo.
 * Decorativa (`alt=""`): el título está en la fila. La duración solo aplica a vídeos con duración conocida.
 */
export function ItemThumb({ item, className }: { item: MaterialItemDto; className?: string }) {
  const { posters, refreshPosters } = usePosters();
  // Con el ahorro de datos la miniatura es decorativa y no se pide: se pinta el icono del tipo (valor en vivo, no hay nada que desmontar).
  const { active: saver } = useDataSaver();
  const [failedUrl, setFailedUrl] = useState<string | null>(null);
  const refreshed = useRef(false);
  // `thumbnailUrl` (YouTube/Bunny) gana; si no, el póster firmado del servicio de vídeo. Si falla (caducado) se piden pósters nuevos UNA vez por montaje.
  const url = item.video?.thumbnailUrl ?? posters[item.id] ?? null;
  const showImage = !saver && !!url && failedUrl !== url && isHttpsUrl(url);
  const onError = () => {
    setFailedUrl(url);
    if (refreshed.current) return;
    refreshed.current = true;
    if (!item.video?.thumbnailUrl) refreshPosters(); // solo el póster firmado caduca; las miniaturas de YouTube/Bunny no
  };
  const Icon = KIND_ICONS[item.kind];
  const duration = item.video?.durationSeconds ? formatDuration(item.video.durationSeconds) : null;
  return (
    <span className={cn('relative inline-flex aspect-video w-24 shrink-0 items-center justify-center overflow-hidden rounded-md bg-fill-subtle text-fg-muted', className)}>
      {showImage
        ? <img src={url} alt="" loading="lazy" onError={onError} className="size-full object-cover" />
        : <Icon aria-hidden strokeWidth={1.75} className="size-icon" />}
      {duration ? <span aria-hidden className="absolute bottom-0.5 right-0.5 rounded bg-black/70 px-1 text-[0.6875rem] tabular-nums text-white">{duration}</span> : null}
    </span>
  );
}
