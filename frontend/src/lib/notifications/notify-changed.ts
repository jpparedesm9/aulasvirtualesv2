import { NOTIFICATIONS_CHANGED } from './constants';

/** Pide a la campana que vuelva a contar los avisos sin leer (tras marcar leídos desde fuera de su panel). */
export const notifyChanged = (): void => { window.dispatchEvent(new Event(NOTIFICATIONS_CHANGED)); };
