import 'server-only';
import { cookies, headers } from 'next/headers';
import { DATA_SAVER_COOKIE, resolveDataSaver, type DataSaverState } from './mode';

/** El modo de ahorro de datos de esta petición (cookie del dispositivo + cabecera `Save-Data`). */
export async function getDataSaver(): Promise<DataSaverState> {
  const [c, h] = await Promise.all([cookies(), headers()]);
  return resolveDataSaver(c.get(DATA_SAVER_COOKIE)?.value, h.get('save-data'));
}
