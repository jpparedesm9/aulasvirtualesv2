'use client';
import { Smartphone } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useSyncExternalStore } from 'react';

/** Menos de 768 px (`md` de Tailwind): los paquetes rara vez son adaptables y no los podemos corregir. */
export const SMALL_SCREEN_QUERY = '(max-width: 767.98px)';

function subscribe(onChange: () => void): () => void {
  if (typeof window.matchMedia !== 'function') return () => undefined;
  const mq = window.matchMedia(SMALL_SCREEN_QUERY);
  mq.addEventListener('change', onChange);
  return () => mq.removeEventListener('change', onChange);
}

/** ¿Pantalla pequeña? Sin `matchMedia` (servidor, jsdom) se asume que no. */
export function useSmallScreen(): boolean {
  return useSyncExternalStore(subscribe, () => typeof window.matchMedia === 'function' && window.matchMedia(SMALL_SCREEN_QUERY).matches, () => false);
}

/**
 * Aviso fijo en pantallas pequeñas: el contenido es de un tercero y puede no adaptarse. Sugiere la pantalla completa solo si el navegador
 * la ofrece (`canFullscreen`; en iPhone no hay API de pantalla completa para un elemento y el botón no aparece).
 */
export function SmallScreenNotice({ canFullscreen = true }: { canFullscreen?: boolean }) {
  const t = useTranslations('scorm.player');
  const small = useSmallScreen();
  if (!small) return null;
  return (
    <p className="flex items-start gap-3 bg-status-info-soft px-4 py-2 text-sm text-status-info-fg">
      <Smartphone aria-hidden strokeWidth={1.75} className="mt-0.5 size-icon shrink-0" />
      <span>{t(canFullscreen ? 'smallScreen' : 'smallScreenNoFullscreen')}</span>
    </p>
  );
}
