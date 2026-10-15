/** Todas las consultas del calendario cuelgan de `['calendar']`: una mutación invalida el prefijo entero. */
export const calendarKey = (...rest: unknown[]) => ['calendar', ...rest] as const;
