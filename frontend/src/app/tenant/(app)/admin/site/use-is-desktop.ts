'use client';
import { useSyncExternalStore } from 'react';

/** `lg` de Tailwind (64rem): el editor es interfaz de la aplicación, así que sigue la ventana, no un contenedor. */
const QUERY = '(min-width: 64rem)';

function subscribe(onChange: () => void): () => void {
  if (typeof window.matchMedia !== 'function') return () => undefined;
  const mq = window.matchMedia(QUERY);
  mq.addEventListener('change', onChange);
  return () => mq.removeEventListener('change', onChange);
}

/** Sin `matchMedia` (servidor, jsdom) se asume pantalla ancha. */
export function useIsDesktop(): boolean {
  return useSyncExternalStore(
    subscribe,
    () => (typeof window.matchMedia === 'function' ? window.matchMedia(QUERY).matches : true),
    () => true,
  );
}
