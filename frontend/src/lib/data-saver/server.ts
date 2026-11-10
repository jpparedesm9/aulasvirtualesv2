import 'server-only';
import { cookies, headers } from 'next/headers';
import { DATA_SAVER_COOKIE, resolveDataSaver, type DataSaverInitial } from './mode';

/** El modo de ahorro de datos de esta petición (cookie del dispositivo + cabecera `Save-Data`). */
export async function getDataSaver(): Promise<Required<DataSaverInitial>> {
  const [c, h] = await Promise.all([cookies(), headers()]);
  const saveData = h.get('save-data');
  return { ...resolveDataSaver(c.get(DATA_SAVER_COOKIE)?.value, saveData), headerSaves: saveData?.trim().toLowerCase() === 'on' };
}
