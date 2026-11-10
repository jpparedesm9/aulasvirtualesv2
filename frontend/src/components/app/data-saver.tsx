'use client';
import { useTranslations } from 'next-intl';
import NextLink from 'next/link';
import { useRouter } from 'next/navigation';
import { createContext, type ComponentPropsWithRef, useCallback, useContext, useMemo, useState, useSyncExternalStore, type ReactNode } from 'react';
import { Badge } from '@/components/ui/badge';
import { DATA_SAVER_COOKIE, type DataSaverInitial, type DataSaverPref, type DataSaverState } from '@/lib/data-saver/mode';

export interface DataSaverValue extends DataSaverState { setPref: (pref: DataSaverPref) => void }

const OUTSIDE: DataSaverValue = { pref: 'auto', active: false, setPref: () => {} };
const Ctx = createContext<DataSaverValue>(OUTSIDE);

/** Lo que consumen vídeo, imágenes, precarga y sondeos: `active` ya junta la cookie, la cabecera `Save-Data` y la señal del navegador. */
export const useDataSaver = (): DataSaverValue => useContext(Ctx);

function writeCookie(pref: DataSaverPref) {
  if (pref === 'auto') { document.cookie = `${DATA_SAVER_COOKIE}=; Path=/; Max-Age=0; SameSite=Lax`; return; }
  const secure = window.location.protocol === 'https:' ? '; Secure' : '';
  document.cookie = `${DATA_SAVER_COOKIE}=${pref}; Path=/; Max-Age=31536000; SameSite=Lax${secure}`;
}

type Connection = EventTarget & { saveData?: boolean };
const connection = () => (navigator as Navigator & { connection?: Connection }).connection;
const browserSaveData = () => connection()?.saveData === true;
function subscribeConnection(onChange: () => void) {
  const c = connection();
  c?.addEventListener('change', onChange);
  return () => c?.removeEventListener('change', onChange);
}

export function DataSaverProvider({ initial, children }: { initial: DataSaverInitial; children: ReactNode }) {
  const router = useRouter();
  // La preferencia sigue al servidor; el valor local solo la adelanta (optimista) hasta que el servidor entregue otra.
  const [pref, setLocal] = useState(initial.pref);
  const [seen, setSeen] = useState(initial.pref);
  if (seen !== initial.pref) { setSeen(initial.pref); setLocal(initial.pref); }
  // `navigator.connection` solo existe en el cliente: el snapshot del servidor es `false` y el real se lee tras hidratar, sin desajuste.
  const browserSaves = useSyncExternalStore(subscribeConnection, browserSaveData, () => false);
  const headerSaves = initial.headerSaves ?? (initial.pref === 'auto' && initial.active);
  const setPref = useCallback((next: DataSaverPref) => { writeCookie(next); setLocal(next); router.refresh(); }, [router]);
  const value = useMemo<DataSaverValue>(
    () => ({ pref, active: pref === 'on' || (pref === 'auto' && (headerSaves || browserSaves)), setPref }),
    [pref, headerSaves, browserSaves, setPref],
  );
  return <Ctx.Provider value={value}>{children}</Ctx.Provider>;
}

/** Marca de la cabecera mientras el modo está activo (no pinta nada si no). Bajo `sm` solo el punto (el texto queda para lectores de pantalla) para que quepa en 320 px. */
export function DataSaverBadge() {
  const t = useTranslations('common.dataSaver');
  const { active } = useDataSaver();
  return active ? <Badge tone="info" dot className="max-sm:w-8 max-sm:justify-center max-sm:px-0"><span className="sr-only sm:not-sr-only">{t('active')}</span></Badge> : null;
}

/**
 * `next/link` que no precarga con el ahorro de datos activo; si no, respeta la prop `prefetch`. React 19: `ref` llega como prop.
 * Vive aquí y no en un módulo propio a propósito: un módulo de cliente nuevo, referenciado desde componentes de servidor, añadía ≈1,1 KB gzip al inicial de toda ruta del inquilino
 * (presupuesto de /tenant/admin/site); `components/ui/app-link.tsx` lo reexporta y es la ruta de importación del resto del código.
 */
export function AppLink({ prefetch, ...props }: ComponentPropsWithRef<typeof NextLink>) {
  return <NextLink prefetch={useDataSaver().active ? false : prefetch} {...props} />;
}
