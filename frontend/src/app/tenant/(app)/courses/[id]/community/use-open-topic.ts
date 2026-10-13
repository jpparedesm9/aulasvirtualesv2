'use client';
import { useSearchParams } from 'next/navigation';
import { useCallback, useEffect, useRef, useState } from 'react';

/** Parámetro de la dirección que lleva el tema abierto (`…/community?tema=ID`): se puede compartir y recargar, y «atrás» cierra el diálogo. */
export const TOPIC_PARAM = 'tema';

/**
 * Qué tema está abierto en el diálogo. El estado es local y la dirección se mantiene al día con `history` (Next integra
 * `pushState`/`replaceState` con `useSearchParams`): abrir apila una entrada, cerrar la desapila si la apilamos aquí o, si el diálogo se
 * abrió al cargar la página con `?tema=`, la reemplaza; «atrás» y «adelante» del navegador sincronizan el estado.
 */
export function useOpenTopic() {
  const params = useSearchParams();
  const [openId, setOpenId] = useState<string | null>(() => params.get(TOPIC_PARAM));
  const pushed = useRef(false);

  useEffect(() => {
    const sync = () => {
      const id = new URLSearchParams(window.location.search).get(TOPIC_PARAM);
      if (!id) pushed.current = false;
      setOpenId(id);
    };
    window.addEventListener('popstate', sync);
    return () => window.removeEventListener('popstate', sync);
  }, []);

  const open = useCallback((id: string) => {
    const url = new URL(window.location.href);
    url.searchParams.set(TOPIC_PARAM, id);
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
    url.searchParams.delete(TOPIC_PARAM);
    window.history.replaceState(null, '', url);
  }, []);

  return { openId, open, close };
}
