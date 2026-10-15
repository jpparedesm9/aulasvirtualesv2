/** Raíz de las claves de retiros de la institución. Módulo puro: lo importan también las páginas de servidor. */
export const withdrawalsKey = ['withdrawals'] as const;
export const withdrawalSummaryKey = [...withdrawalsKey, 'summary'] as const;
/** Sin página devuelve la raíz de todas las páginas del historial (para invalidarlas juntas). */
export const withdrawalHistoryKey = (page?: number) => (page === undefined ? [...withdrawalsKey, 'history'] as const : [...withdrawalsKey, 'history', page] as const);
/** Filas por página del historial (el backend admite 1–100). */
export const HISTORY_SIZE = 20;
