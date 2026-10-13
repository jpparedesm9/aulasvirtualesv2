'use client';
import { BookOpen, CirclePlay, FileText, Link2, MessagesSquare } from 'lucide-react';
import { useTranslations } from 'next-intl';
import type { ItemKind, MaterialItemDto } from '@/lib/api/types';
import { extensionOf, hostOf } from '@/lib/material/files';
import { formatBytes } from '@/lib/utils/datetime';

export const KIND_ICONS = { PAGE: BookOpen, FILE: FileText, LINK: Link2, VIDEO: CirclePlay, FORUM: MessagesSquare } as const;

export function KindIcon({ kind }: { kind: ItemKind }) {
  const t = useTranslations('material');
  const Icon = KIND_ICONS[kind];
  return (
    <span className="inline-flex size-9 shrink-0 items-center justify-center rounded-md bg-fill-subtle text-fg-muted">
      <Icon aria-hidden strokeWidth={1.75} className="size-icon" />
      <span className="sr-only">{t(`kind${kind}`)}</span>
    </span>
  );
}

/** Página de la actividad de un ítem FORUM (la resuelve el servidor a su espacio). */
export const forumHref = (courseId: string, itemId: string) => `/courses/${encodeURIComponent(courseId)}/community/activities/${encodeURIComponent(itemId)}`;

/** 75 → "1:15"; 3725 → "1:02:05". */
export function formatDuration(seconds: number): string {
  const s = Math.max(0, Math.round(seconds));
  const h = Math.floor(s / 3600);
  const m = Math.floor((s % 3600) / 60);
  const pad = (n: number) => String(n).padStart(2, '0');
  return h > 0 ? `${h}:${pad(m)}:${pad(s % 60)}` : `${m}:${pad(s % 60)}`;
}

/** Línea secundaria: tamaño y extensión del archivo, host del enlace, «YouTube» o la duración del vídeo de Bunny. */
export function itemMeta(item: MaterialItemDto): string {
  if (item.file) return [formatBytes(item.file.sizeBytes), extensionOf(item.file.filename).toUpperCase()].filter(Boolean).join(' · ');
  if (item.link) return hostOf(item.link.url);
  if (item.video) return item.video.provider === 'YOUTUBE' ? 'YouTube' : item.video.durationSeconds ? formatDuration(item.video.durationSeconds) : '';
  return '';
}
