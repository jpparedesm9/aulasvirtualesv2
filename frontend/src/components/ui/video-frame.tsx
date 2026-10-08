import { cn } from '@/lib/utils/cn';

export interface VideoFrameProps { src: string; title: string; className?: string }

/**
 * Reproductor incrustado 16:9 (YouTube sin cookies o Bunny Stream). Sin autoplay; pantalla completa e imagen en imagen permitidas.
 * `strict-origin-when-cross-origin`: YouTube rechaza embeds sin Referer (error 153) y a Bunny no le perjudica.
 * Sin `sandbox`: los reproductores de YouTube y Bunny necesitan scripts y su propio origen a la vez, y con él dejan de funcionar.
 */
export function VideoFrame({ src, title, className }: VideoFrameProps) {
  return (
    <div className={cn('aspect-video w-full overflow-hidden rounded-xl bg-bg-sunken', className)}>
      <iframe src={src} title={title} className="size-full border-0" loading="lazy"
        allow="accelerometer; gyroscope; encrypted-media; picture-in-picture; fullscreen" allowFullScreen
        referrerPolicy="strict-origin-when-cross-origin" />
    </div>
  );
}
