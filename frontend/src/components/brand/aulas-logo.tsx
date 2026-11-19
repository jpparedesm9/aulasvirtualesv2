import { cn } from '@/lib/utils/cn';

/**
 * La nube de AulasVirtuales: tres círculos y una base plana, sólida y de un solo color (toma `currentColor`).
 * Es la marca de la plataforma; cada institución lleva su propio logo (`components/app/brand.tsx`).
 * La misma geometría está en `public/brand/logo-mark.svg` y `logo-lockup.svg` (favicon y usos fuera de la app): si cambia aquí, cambia allí.
 * Solo se usa como marca (logotipo), nunca como adorno de fondo.
 */
export function CloudMark({ className }: { className?: string }) {
  return (
    <svg viewBox="0 0 64 42" aria-hidden focusable="false" fill="currentColor" className={className}>
      <circle cx="13.5" cy="29.5" r="10.5" />
      <circle cx="27" cy="16" r="14.5" />
      <circle cx="48" cy="27" r="13" />
      <rect x="13.5" y="19" width="34.5" height="21" />
    </svg>
  );
}

/**
 * Logotipo: nube + «AulasVirtuales» en una sola palabra, Geist bold con interletraje apretado.
 * `tone="on-dark"` es el blanco sobre las bandas de verde bosque; `on-light` es el verde sobre fondos claros.
 * El nombre es texto real (no imagen), así que el lector de pantalla y la selección lo ven.
 */
export function AulasLogo({ tone = 'on-light', className }: { tone?: 'on-light' | 'on-dark'; className?: string }) {
  return (
    <span className={cn('inline-flex items-center gap-4 font-display font-bold leading-none tracking-tighter', className)}>
      <CloudMark className={cn('h-6 w-auto shrink-0 sm:h-7', tone === 'on-dark' ? 'text-white' : 'text-forest-600')} />
      <span className={cn('text-[1.0625rem] sm:text-xl', tone === 'on-dark' ? 'text-white' : 'text-forest-900')}>AulasVirtuales</span>
    </span>
  );
}
