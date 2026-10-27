import type { Ref } from 'react';
import { cn } from '@/lib/utils/cn';

/** Solo se incrusta por https: un `javascript:`, `data:` o `http:` (o una URL ilegible) nunca llega a un iframe. */
export function isHttpsUrl(src: string): boolean {
  try { return new URL(src).protocol === 'https:'; } catch { return false; }
}

export interface VideoFrameProps {
  src: string; title: string; className?: string;
  /** Ref del <iframe>: quien lo usa filtra los `message` por `contentWindow`. */
  iframeRef?: Ref<HTMLIFrameElement>;
  onLoad?: () => void;
  /** Permisos del iframe; por defecto los de YouTube/Bunny. El servicio de vídeo pide «fullscreen; autoplay». */
  allow?: string;
}

const DEFAULT_ALLOW = 'accelerometer; gyroscope; encrypted-media; picture-in-picture; fullscreen';

/**
 * Reproductor incrustado 16:9 (YouTube sin cookies, Bunny Stream o el servicio de vídeo). Sin autoplay; pantalla completa e imagen en imagen permitidas.
 * `strict-origin-when-cross-origin`: YouTube rechaza embeds sin Referer (error 153) y a Bunny no le perjudica.
 * No renderiza nada si `src` no es https.
 * Sin `sandbox`: los reproductores de YouTube y Bunny necesitan scripts y su propio origen a la vez, y con él dejan de funcionar.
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
