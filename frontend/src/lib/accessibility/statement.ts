/**
 * Datos de la declaración de accesibilidad (spec Frente A §7.2). Se actualizan a mano tras cada revisión (ver docs/accesibilidad/revision-manual.md):
 * `screenReaders` lista SOLO los lectores con los que alguien hizo la pasada (hoy ninguno: la pasada con VoiceOver está pendiente; al hacerla
 * se añade `'VoiceOver'`) y `reflowExcluded` las rutas que no cumplen el reflow (hoy ninguna).
 */
export const STATEMENT = {
  standard: 'WCAG 2.1 AA',
  evaluatedOn: '2026-11-10',
  screenReaders: [] as string[],
  reflowExcluded: [] as string[],
};
