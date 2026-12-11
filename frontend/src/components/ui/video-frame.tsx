import type { Ref } from 'react';
import { cn } from '@/lib/utils/cn';

/** Only https is embedded: a `javascript:`, `data:` or `http:` (or unreadable) URL never reaches an iframe. */
export function isHttpsUrl(src: string): boolean {
  try { return new URL(src).protocol === 'https:'; } catch { return false; }
}

export interface VideoFrameProps {
  src: string; title: string; className?: string;
  /** Ref of the <iframe>: its user filters `message` events by `contentWindow`. */
  iframeRef?: Ref<HTMLIFrameElement>;
  onLoad?: () => void;
  /** Iframe permissions; by default those of YouTube. The video service asks for «fullscreen; autoplay». */
  allow?: string;
}

const DEFAULT_ALLOW = 'accelerometer; gyroscope; encrypted-media; picture-in-picture; fullscreen';

/**
 * Embedded 16:9 player (cookieless YouTube or the video service). No autoplay; fullscreen and picture-in-picture allowed.
 * `strict-origin-when-cross-origin`: YouTube rejects embeds without Referer (error 153).
 * Renders nothing if `src` is not https.
 * No `sandbox`: the embedded players need scripts and their own origin at the same time, and stop working with it.
 */
export function VideoFrame({ src, title, className, iframeRef, onLoad, allow = DEFAULT_ALLOW }: VideoFrameProps) {
  if (!isHttpsUrl(src)) return null;
  return (
    <div className={cn('aspect-video w-full overflow-hidden rounded-xl bg-bg-sunken animate-in fade-in-0 duration-200 ease-out motion-reduce:animate-none', className)}>
      <iframe ref={iframeRef} onLoad={onLoad} src={src} title={title} className="size-full border-0" loading="lazy"
        allow={allow} allowFullScreen
        referrerPolicy="strict-origin-when-cross-origin" />
    </div>
  );
}
