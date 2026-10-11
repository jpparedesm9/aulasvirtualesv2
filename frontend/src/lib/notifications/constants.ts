/** Intervalo de consulta del contador de avisos sin leer. */
export const POLL_MS = 60_000;
/** Avisos que carga el panel de la campana (la lista completa vive en /notifications). */
export const PANEL_SIZE = 20;
/** El backend limita el contador a 100: ese valor significa «100 o más». */
export const COUNT_CAP = 100;
/** Mismo tamaño de página en la lista completa (el backend admite hasta 50). */
export const LIST_SIZE = 20;
/** Evento de `window` que avisa a la campana de que cambió algún aviso (lo emite la lista completa) para que recuente al instante. */
export const NOTIFICATIONS_CHANGED = 'notifications:changed';
