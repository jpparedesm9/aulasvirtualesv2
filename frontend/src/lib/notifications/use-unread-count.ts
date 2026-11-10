'use client';
import { useCallback, useEffect, useRef, useState } from 'react';
import { useDataSaver } from '@/components/app/data-saver';
import { api } from '@/lib/api/client';
import type { UnreadCount } from '@/lib/api/types';
import { pollInterval } from '@/lib/data-saver/poll';
import { NOTIFICATIONS_CHANGED, POLL_MS } from './constants';

const visible = () => document.visibilityState !== 'hidden';

/**
 * Contador de avisos sin leer: pide al montar y cada `POLL_MS` (cinco veces más espaciado con el ahorro de datos), en pausa con la pestaña oculta, y una vez al volver a verla o al enfocar la ventana.
 * Un fallo de red se ignora (se conserva el último valor); si hay varias peticiones en vuelo solo cuenta la última. `refresh` pide en el acto (tras abrir el panel o marcar avisos).
 */
export function useUnreadCount(): { count: number; refresh: () => void } {
  const { active: saving } = useDataSaver();
  const [count, setCount] = useState(0);
  const inFlight = useRef(false);
  const latest = useRef(0);
  const ask = useCallback(() => {
    // Gana la última petición emitida: una respuesta lenta anterior no pisa el valor ya corregido.
    const mine = ++latest.current;
    inFlight.current = true;
    api.get<UnreadCount>('tenant/notifications/unread-count').then((r) => { if (mine === latest.current && typeof r?.count === 'number') setCount(r.count); }, () => undefined).finally(() => { if (mine === latest.current) inFlight.current = false; });
  }, []);
  useEffect(() => {
    ask();
    // Volver a la pestaña dispara visibilitychange y focus a la vez: una sola petición.
    const wake = () => { if (visible() && !inFlight.current) ask(); };
    const timer = setInterval(wake, pollInterval(POLL_MS, saving));
    document.addEventListener('visibilitychange', wake);
    window.addEventListener('focus', wake);
    window.addEventListener(NOTIFICATIONS_CHANGED, ask);
    return () => { clearInterval(timer); document.removeEventListener('visibilitychange', wake); window.removeEventListener('focus', wake); window.removeEventListener(NOTIFICATIONS_CHANGED, ask); };
  }, [ask, saving]);
  return { count, refresh: ask };
}
