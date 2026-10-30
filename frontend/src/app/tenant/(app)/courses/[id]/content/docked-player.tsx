'use client';
import { X } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useEffect, useRef, useState, type ReactNode } from 'react';
import { Button } from '@/components/ui';
import type { NativeVideoControl } from '@/components/ui/native-video';
import { cn } from '@/lib/utils/cn';

// La barra no captura clics: solo los botones, para no tapar los controles del propio reproductor.
const BTN = 'pointer-events-auto bg-bg-surface/90 shadow';

/**
 * Mini reproductor: al leer bajo el vídeo, si ya empezó y su hueco sale de pantalla por arriba, el MISMO elemento pasa a `position: fixed`
 * (solo cambian clases del contenedor: mover el iframe en el DOM lo recargaría). El hueco conserva la altura que tenía el reproductor. Sin transiciones.
 */
export function DockedPlayer({ started, onClose, control, children }: { started: boolean; onClose?: () => void; control: NativeVideoControl; children: ReactNode }) {
  const t = useTranslations('material');
  const slot = useRef<HTMLDivElement>(null);
  const [above, setAbove] = useState(false);
  const [hole, setHole] = useState(0);
  const [closed, setClosed] = useState(false);
  useEffect(() => {
    const el = slot.current;
    if (!el || typeof IntersectionObserver === 'undefined') return;
    const io = new IntersectionObserver(([e]) => {
      if (!e) return;
      const ab = !e.isIntersecting && e.boundingClientRect.top < 0;
      // El hueco conserva la altura natural del reproductor (también si es más alto, p. ej. con el aviso de fallo) mientras el vídeo flota.
      if (ab) setHole(el.getBoundingClientRect().height);
      setAbove(ab);
      if (!ab) setClosed(false);
    });
    io.observe(el);
    return () => io.disconnect();
  }, []);
  const docked = started && above && !closed;
  const back = () => {
    slot.current?.focus({ preventScroll: true });
    slot.current?.scrollIntoView({ behavior: window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth', block: 'center' });
  };
  return (
    <div ref={slot} tabIndex={-1} style={above && hole ? { minHeight: hole } : undefined} className="relative w-full outline-none">
      <div className={cn(docked && 'fixed inset-auto bottom-[calc(5.5rem+env(safe-area-inset-bottom))] right-3 z-30 aspect-video !h-auto w-72 max-w-[calc(100vw-1.5rem)] overflow-hidden rounded-xl shadow-xl ring-1 ring-border-subtle lg:bottom-4 lg:right-4', closed && above && 'hidden')}>
        {children}
        {docked ? (
          <div className="pointer-events-none absolute inset-x-0 top-0 flex justify-between gap-2 p-2">
            <Button variant="secondary" size="sm" className={BTN} onClick={back}>{t('dockBack')}</Button>
            <Button variant="secondary" size="sm" iconOnly className={BTN} aria-label={t('dockClose')} onClick={() => { control.pause(); setClosed(true); slot.current?.focus({ preventScroll: true }); onClose?.(); }}><X aria-hidden className="size-4" /></Button>
          </div>
        ) : null}
      </div>
    </div>
  );
}
