export interface PlayerOptions {
  /** Pide un intento nuevo tras terminar el último. */ newAttempt?: boolean;
  /** Vista previa del personal: no guarda nada. */ preview?: boolean;
}

/** La pantalla del reproductor (ruta propia, cargada aparte del aula): `?newAttempt=1` o `?preview=1`. */
export function scormPlayerHref(courseId: string, itemId: string, { newAttempt, preview }: PlayerOptions = {}): string {
  const params = [newAttempt ? 'newAttempt=1' : null, preview ? 'preview=1' : null].filter(Boolean).join('&');
  return `/courses/${encodeURIComponent(courseId)}/scorm/${encodeURIComponent(itemId)}${params ? `?${params}` : ''}`;
}
