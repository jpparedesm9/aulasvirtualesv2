'use client';
import { useRef, useState } from 'react';
import { useDataSaver } from '@/components/app/data-saver';
import type { MaterialItemDto } from '@/lib/api/types';
import { isHttpsUrl } from '@/components/ui/video-frame';
import { usePosters } from '@/lib/material/posters';
import { cn } from '@/lib/utils/cn';
import { formatDuration, KIND_ICONS } from './item-meta';

/**
 * 16:9 item thumbnail: the video one (YouTube or video service) if it is https and loads; otherwise a placeholder with the kind icon.
 * Decorative (`alt=""`): the title is in the row. The duration only applies to videos with a known duration.
 */
export function ItemThumb({ item, className }: { item: MaterialItemDto; className?: string }) {
  const { posters, refreshPosters } = usePosters();
  // With data saver the thumbnail is decorative and is not requested: the kind icon is drawn (live value, nothing to unmount).
  const { active: saver } = useDataSaver();
  const [failedUrl, setFailedUrl] = useState<string | null>(null);
  const refreshed = useRef(false);
  // `thumbnailUrl` (YouTube) wins; otherwise the signed poster of the video service. If it fails (expired) new posters are requested ONCE per mount.
  const url = item.video?.thumbnailUrl ?? posters[item.id] ?? null;
  const showImage = !saver && !!url && failedUrl !== url && isHttpsUrl(url);
  const onError = () => {
    setFailedUrl(url);
    if (refreshed.current) return;
    refreshed.current = true;
    if (!item.video?.thumbnailUrl) refreshPosters(); // only the signed poster expires; YouTube thumbnails do not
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
