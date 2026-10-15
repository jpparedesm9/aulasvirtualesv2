'use client';
import { useSearchParams } from 'next/navigation';
import { useCallback, useEffect, useRef, useState } from 'react';
import { EVENT_PARAM } from '@/lib/community/constants';

/**
 * Qué evento está abierto en el diálogo de detalle (`?evento=ID`), como `useOpenTopic` con los temas del muro: abrir apila una entrada en
 * el historial (la dirección se puede compartir), cerrar la desapila si la apilamos aquí o, si se llegó con `?evento=`, la reemplaza;
 * «atrás» y «adelante» del navegador sincronizan el estado.
 */
export function useOpenEvent() {
  const params = useSearchParams();
  const [openId, setOpenId] = useState<string | null>(() => params.get(EVENT_PARAM));
  const pushed = useRef(false);

  useEffect(() => {
    const sync = () => {
      const id = new URLSearchParams(window.location.search).get(EVENT_PARAM);
      if (!id) pushed.current = false;
      setOpenId(id);
    };
    window.addEventListener('popstate', sync);
    return () => window.removeEventListener('popstate', sync);
  }, []);

  const open = useCallback((id: string) => {
    const url = new URL(window.location.href);
    url.searchParams.set(EVENT_PARAM, id);
    window.history.pushState(null, '', url);
    pushed.current = true;
    setOpenId(id);
  }, []);

  const close = useCallback(() => {
    setOpenId(null);
    if (pushed.current) {
      pushed.current = false;
      window.history.back();
      return;
    }
    const url = new URL(window.location.href);
    url.searchParams.delete(EVENT_PARAM);
    window.history.replaceState(null, '', url);
  }, []);

  return { openId, open, close };
}
