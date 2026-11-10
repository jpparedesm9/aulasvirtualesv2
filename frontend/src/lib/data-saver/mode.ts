/** Modo de ahorro de datos por dispositivo: preferencia en la cookie `av_ds` (la escribe el navegador) y la cabecera `Save-Data` de la petición. */
export type DataSaverPref = 'auto' | 'on' | 'off';
export interface DataSaverState { pref: DataSaverPref; active: boolean }

/** Lo que el servidor entrega al cliente: además del estado, si la petición traía `Save-Data: on` (señal que el cliente no puede cambiar). */
export interface DataSaverInitial extends DataSaverState { headerSaves?: boolean }

export const DATA_SAVER_COOKIE = 'av_ds';
export const DATA_SAVER_PREFS: readonly DataSaverPref[] = ['auto', 'on', 'off'];

/** `on`/`off` explícitos mandan; cualquier otro valor de la cookie es «automático», que sigue a la cabecera `Save-Data: on`. */
export function resolveDataSaver(cookie: string | undefined, saveData: string | null): DataSaverState {
  if (cookie === 'on') return { pref: 'on', active: true };
  if (cookie === 'off') return { pref: 'off', active: false };
  return { pref: 'auto', active: saveData?.trim().toLowerCase() === 'on' };
}
