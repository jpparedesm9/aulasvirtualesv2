'use client';
import { useState } from 'react';
import { cn } from '@/lib/utils/cn';

export interface AvatarProps { name: string; src?: string | null; size?: 'sm' | 'md' | 'lg' | 'xl'; seed?: string; className?: string }

const SIZES = { sm: 'size-avatar-sm text-2xs', md: 'size-avatar-md text-xs', lg: 'size-avatar-lg text-sm', xl: 'size-avatar-xl text-lg' } as const;
/** Gradientes del design system (iris, citrus→coral, sky, leaf, coral, violeta, dorado, menta). */
const HUES = [
  'from-iris-300 to-iris-500', 'from-citrus-300 to-coral-500', 'from-sky-300 to-sky-500', 'from-leaf-300 to-leaf-500',
  'from-coral-300 to-coral-500', 'from-iris-400 to-iris-700', 'from-citrus-400 to-citrus-600', 'from-leaf-200 to-sky-400',
];

export function initialsOf(name: string): string {
  const parts = name.trim().split(/\s+/).filter(Boolean);
  const first = parts[0]?.[0] ?? '';
  const last = parts.length > 1 ? (parts[parts.length - 1]![0] ?? '') : (parts[0]?.[1] ?? '');
  return (first + last).toUpperCase();
}

export function hueIndex(seed: string): number {
  let h = 0;
  for (let i = 0; i < seed.length; i++) h = (h * 31 + seed.charCodeAt(i)) >>> 0;
  return h % HUES.length;
}

export function Avatar({ name, src, size = 'md', seed, className }: AvatarProps) {
  const [broken, setBroken] = useState(false);
  const hue = hueIndex(seed ?? name);
  const showImage = Boolean(src) && !broken;
  return (
    <span data-hue={hue} role="img" aria-label={name}
      className={cn('inline-flex shrink-0 select-none items-center justify-center overflow-hidden rounded-full bg-gradient-to-br font-semibold text-fg-on-brand', HUES[hue], SIZES[size], className)}>
      {showImage ? <img src={src!} alt="" className="size-full object-cover" onError={() => setBroken(true)} /> : <span aria-hidden>{initialsOf(name)}</span>}
    </span>
  );
}

export function AvatarGroup({ items, max = 4, size = 'sm', className }: { items: AvatarProps[]; max?: number; size?: AvatarProps['size']; className?: string }) {
  const shown = items.slice(0, max);
  const rest = items.length - shown.length;
  return (
    <span className={cn('inline-flex -space-x-4', className)}>
      {shown.map((a, i) => <Avatar key={`${a.name}-${i}`} {...a} size={size} className="ring-2 ring-bg-surface" />)}
      {rest > 0 ? <span className={cn('inline-flex items-center justify-center rounded-full bg-fill-subtle font-semibold text-fg-muted ring-2 ring-bg-surface', SIZES[size ?? 'sm'])}>+{rest}</span> : null}
    </span>
  );
}
