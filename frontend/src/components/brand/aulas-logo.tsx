import { cn } from '@/lib/utils/cn';

/**
 * La nube de AulasVirtuales: tres círculos y una base plana, sólida y de un solo color (toma `currentColor`).
 * Es la marca de la plataforma; cada institución lleva su propio logo (`components/app/brand.tsx`).
 * La misma geometría está en `public/brand/logo-mark.svg` y `logo-lockup.svg` (favicon y usos fuera de la app): si cambia aquí, cambia allí.
 */
export function CloudMark({ className, tight = false }: { className?: string; tight?: boolean }) {
  return (
    // `tight` recorta el lienzo a la nube (base y cima a ras): así las nubes del horizonte se apoyan sin rendija en el borde de la sección.
    <svg viewBox={tight ? '0 1.5 64 38.5' : '0 0 64 42'} aria-hidden focusable="false" fill="currentColor" className={className}>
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

/** Anchos de las nubes del horizonte, de izquierda a derecha (literales completos para que Tailwind los detecte). */
const HORIZON = ['w-[5rem]', 'w-[8rem]', 'w-[6.5rem]', 'w-[10rem]', 'w-[5.5rem]', 'w-[9rem]', 'w-[7rem]', 'w-[10.5rem]', 'w-[6rem]', 'w-[8.5rem]', 'w-[5rem]', 'w-[9.5rem]'];

/**
 * Horizonte de nubes enteras al pie de una banda verde: sus bases planas se apoyan en el borde inferior y su color es el de la sección
 * que viene debajo (`tone`), de modo que la banda termina en nubes y no en una raya. Decorativo; queda detrás del contenido.
 * El contenedor que lo aloja debe ser `relative isolate overflow-hidden`.
 */
export function CloudHorizon({ tone }: { tone: 'app' | 'surface' }) {
  return (
    <div aria-hidden className="pointer-events-none absolute inset-x-0 bottom-0 -z-10 flex items-end justify-between overflow-hidden">
      {HORIZON.map((w, i) => (
        <CloudMark key={i} tight className={cn('h-auto shrink-0', w, tone === 'app' ? 'text-bg-app' : 'text-bg-surface', i > 5 && 'max-sm:hidden', i > 8 && 'max-lg:hidden')} />
      ))}
    </div>
  );
}

/**
 * Una nube entera para el fondo de las bandas verdes (hero y cierre): blanca y casi transparente, detrás del contenido, sin
 * interacción ni lectura (decorativa). Va completa (nunca recortada por el borde) para que se lea como nube y no como mancha.
 * Deriva muy despacio; con movimiento reducido queda quieta (`.av-cloud-a` en tailwind.css). `cloudClassName` la coloca y la dimensiona.
 * El contenedor que la aloja debe ser `relative isolate overflow-hidden`.
 */
export function CloudField({ className, cloudClassName }: { className?: string; cloudClassName?: string }) {
  return (
    <div aria-hidden className={cn('pointer-events-none absolute inset-0 -z-10 overflow-hidden', className)}>
      {/* La transparencia va en el SVG entero (`opacity`), no en el relleno: si fuera por forma, los círculos solapados se verían como piezas. */}
      <CloudMark className={cn('av-cloud-a absolute max-w-none text-white opacity-[0.1]', cloudClassName)} />
    </div>
  );
}
