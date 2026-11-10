'use client';
import { useEffect, useRef, useState, type ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';
import { Button } from './button';

const FOCUS_TARGET = 'iframe, video, audio, img[tabindex], [tabindex], a[href], button';

export interface ClickToLoadProps {
  /** Texto visible del botón («Cargar vídeo»). */
  label: string;
  /** Nombre del contenido que se va a cargar. */
  title: string;
  /** Dato secundario (duración, tamaño…). */
  meta?: string;
  /** Tamaño del recuadro: el que tendrá el contenido (p. ej. `aspect-video w-full`), para que al cargar nada se mueva. */
  className?: string;
  children: ReactNode;
}

/**
 * Recuadro que no monta `children` (iframe, vídeo, imagen) hasta que se pide. Tras el clic el foco pasa al contenido;
 * una vez cargado queda cargado aunque cambie el modo que lo motivó.
 */
export function ClickToLoad({ label, title, meta, className, children }: ClickToLoadProps) {
  const [loaded, setLoaded] = useState(false);
  const content = useRef<HTMLDivElement>(null);
  // Solo al cargar: en el primer render `loaded` es falso y el foco no se toca.
  // El foco va al primer elemento con nombre propio (el iframe con su `title`); si no hay ninguno, al contenedor, que se anuncia como grupo con el título.
  useEffect(() => {
    if (!loaded) return;
    const box = content.current;
    (box?.querySelector<HTMLElement>(FOCUS_TARGET) ?? box)?.focus();
  }, [loaded]);
  // Conserva el tamaño que reservaba el recuadro: un hijo con `size-full` no se colapsa dentro de un contenedor sin altura.
  if (loaded) return <div ref={content} tabIndex={-1} role="group" aria-label={title} className={cn('outline-none', className)}>{children}</div>;
  return (
    <div className={cn('flex flex-col items-center justify-center gap-3 rounded-xl border border-border-subtle bg-bg-sunken p-4 text-center', className)}>
      <p className="text-sm font-medium text-fg-primary">{title}</p>
      {meta ? <p className="text-xs text-fg-muted">{meta}</p> : null}
      <Button type="button" variant="secondary" size="sm" onClick={() => setLoaded(true)}>{label}</Button>
    </div>
  );
}
