/**
 * Sistema visual de la landing: las clases que se repiten, en un solo lugar. Los colores salen de los tokens semánticos de
 * `styles/tailwind.css` (blanco cálido `bg-app`, verde salvia `bg-sunken`, blanco `bg-surface`, verde bosque `forest-*`); aquí solo se fija
 * cómo se usan: escala tipográfica, ritmo vertical, contenedores, bordes y sombras. Sombras suaves (`shadow-sm`/`shadow-md`); `shadow-xl`
 * queda para las tarjetas blancas que flotan sobre el verde.
 */

/** Contenedor de página. */
export const WRAP = 'mx-auto w-full max-w-7xl px-6 sm:px-9 lg:px-10';

/** Ritmo vertical: sección normal y sección compacta (72 px / 56 px en móvil → 96 px / 72 px en escritorio). */
export const SECTION = 'py-12 lg:py-13';
export const SECTION_TIGHT = 'py-11 lg:py-12';

/** Escala tipográfica (Geist): titular de página, de sección, de bloque y entradilla. */
export const H1 = 'font-display text-4xl font-bold leading-[1.04] tracking-tighter text-balance sm:text-5xl';
export const H2 = 'font-display text-3xl font-semibold leading-[1.08] tracking-tighter text-fg-primary text-balance sm:text-4xl lg:text-[2.75rem]';
export const H3 = 'font-display text-xl font-semibold leading-snug tracking-tight text-fg-primary text-balance sm:text-2xl';
export const LEAD = 'text-lg leading-relaxed text-fg-muted text-pretty';
export const BODY = 'text-base leading-relaxed text-fg-muted text-pretty';

/** Superficies: tarjeta blanca sobre fondo claro, panel salvia y tarjeta blanca sobre verde. */
export const CARD = 'rounded-xl bg-bg-surface ring-1 ring-inset ring-border-subtle shadow-xs';
export const PANEL = 'rounded-2xl bg-bg-sunken ring-1 ring-inset ring-border-subtle';
export const CARD_ON_GREEN = 'rounded-2xl bg-bg-surface text-fg-default shadow-xl ring-1 ring-black/5';

/** Selección de texto sobre una banda verde (el acento sería del mismo color que el fondo). */
export const SELECTION_ON_GREEN = 'selection:bg-white selection:text-forest-700';

/** Píldora de estado de los fragmentos de interfaz. */
export const CHIP = 'shrink-0 rounded-full px-4 py-1 text-2xs font-medium';
