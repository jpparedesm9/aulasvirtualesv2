export interface CspOrigins {
  imgOrigins: string[];
  connectOrigins: string[];
  /** Orígenes que la página puede incrustar en <iframe> (PDF prefirmados de S3) o reproducir en <audio>/<video>. Los reproductores van en MEDIA_FRAME_ORIGINS. */
  frameOrigins?: string[];
  /** Host del CDN de Bunny para las miniaturas (MEDIA_CDN_ORIGINS). */
  mediaImgOrigins?: string[];
  /** Orígenes que solo se pueden incrustar en <iframe> (reproductor del servicio de vídeo, VIDEO_SERVICE_ORIGINS): nunca van a media-src. */
  frameOnlyOrigins?: string[];
  /** Fuentes de red de RealtimeKit (REALTIMEKIT_ORIGINS, p. ej. `https://*.host`): solo la página de la reunión (`/meet/*`) las pasa. Con ellas la política añade `connect-src` (cada una y su gemela `wss://`), `blob:` en `media-src` y `worker-src 'self' blob:`; sin ellas, nada de eso existe. */
  realtimeOrigins?: string[];
  /** Orígenes del Paybox de PagoPlux y de jQuery (DEFAULT_PAGOPLUX_ORIGINS + PAGOPLUX_ORIGINS): solo la página de pago (`/pagar`) los pasa. Con ellos la
   *  política los añade a `script-src`, `style-src`, `font-src`, `img-src`, `connect-src`, `frame-src` y `form-action`, y agrega `script-src-attr`
   *  con el hash del único manejador en línea del Paybox y, solo a `frame-src`, el desafío 3DS de Cardinal; vacío o ausente, la política es idéntica a la de siempre. Nunca añade `'unsafe-eval'`
   *  ni `'unsafe-inline'`. */
  paymentOrigins?: string[];
}

/**
 * Manejadores de evento en línea que el script del Paybox escribe en la página de pago: el botón de cerrar del modal lleva
 * `onclick="Data.closeModal()"` (observado en el sandbox el 2026-11-20; sin permiso, la CSP lo bloquea y la «X» no cierra el modal).
 * Se admiten por hash con `'unsafe-hashes'` en `script-src-attr`, no con `'unsafe-inline'`: el hash es el SHA-256 en base64 del texto exacto del
 * atributo, así que solo ese manejador corre. Si PagoPlux cambia el texto, la «X» deja de funcionar y se añade el hash nuevo aquí.
 */
export const PAYBOX_INLINE_HANDLER_HASHES = ["'sha256-TkxbG2MFB2GW2QBUmlyYvNXBLchfUSJQx/NFyEDeoQc='"] as const;

/**
 * Destinos a los que el iframe del Paybox se navega a sí mismo: con tarjeta y 3DS, `PaymentCard.js` escribe en `paybox.html` un
 * `<form id="step_up_form" method="POST" target="_self">` con el JWT y lo envía al desafío de Cardinal (`*.cardinalcommerce.com`). Esa navegación del
 * iframe hijo la valida la `frame-src` de ESTA página (la del padre), no la del Paybox, y sin el host Chrome muestra «This content is blocked»
 * justo después de «Completar Pago» (observado en el sandbox el 2026-11-20). Solo `frame-src` y solo en `/pagar`: los marcos anidados de Cardinal
 * (recolección de datos del dispositivo, desafío del banco) cuelgan del Paybox y los gobierna su propia política.
 */
export const PAYBOX_FRAME_ORIGINS = ['https://*.cardinalcommerce.com'] as const;

/** Reproductores admitidos (spec de material §9): YouTube sin cookies y el reproductor de Bunny Stream. */
export const MEDIA_FRAME_ORIGINS = ['https://www.youtube-nocookie.com', 'https://player.mediadelivery.net'] as const;
export const MEDIA_IMG_ORIGINS = ['https://i.ytimg.com'] as const;
/** Subida TUS directa del navegador a Bunny (ningún byte de vídeo pasa por el backend). */
export const MEDIA_CONNECT_ORIGINS = ['https://video.bunnycdn.com'] as const;

/** CSP estricta por respuesta: scripts y estilos solo con nonce; imágenes/conexiones solo self + S3 (+ miniaturas de YouTube); marcos solo S3 + YouTube sin cookies. `dev` añade 'unsafe-eval' (Next dev).
 *  `selfFraming` permite que la propia app la incruste (`frame-ancestors 'self'`): solo la vista previa del editor de tema.
 *  `blobFrames` añade `blob:` a `frame-src`: solo la vista previa del editor de plantillas de certificado (/admin/certificates), que pinta en un
 *  <iframe> el PDF que el navegador acaba de recibir (URL.createObjectURL). El PDF lo genera el servidor y nunca lleva contenido de otra persona.
 *  `blobMedia` añade `blob:` a `media-src`: el diálogo de subida abre el vídeo elegido en un <video> con URL.createObjectURL para leer su
 *  duración y comprobar que se reproduce; sin ello la CSP rechaza la carga (MEDIA_ERR_SRC_NOT_SUPPORTED) y parecería un códec no soportado.
 *  Solo afecta a <audio>/<video> con URL creadas por la propia página. */
export function buildCsp(nonce: string, origins: CspOrigins, opts: { dev?: boolean; selfFraming?: boolean; blobFrames?: boolean; blobMedia?: boolean } = {}): string {
  const clean = (xs: string[]) => xs.filter((x) => x && x.trim().length > 0).map((x) => x.trim());
  const img = ["'self'", 'data:', ...clean(origins.imgOrigins), ...MEDIA_IMG_ORIGINS, ...clean(origins.mediaImgOrigins ?? [])].join(' ');
  const frame = ["'self'", ...(opts.blobFrames ? ['blob:'] : []), ...clean(origins.frameOrigins ?? []), ...clean(origins.frameOnlyOrigins ?? []), ...MEDIA_FRAME_ORIGINS].join(' ');
  const realtime = clean(origins.realtimeOrigins ?? []);
  const withRealtime = realtime.length > 0;
  // Cada https tiene su gemela wss (el kit abre WebSockets al mismo host); sin duplicados si la lista ya trae ambas.
  const realtimeConnect = [...new Set(realtime.flatMap((o) => (o.startsWith('https://') ? [o, `wss://${o.slice('https://'.length)}`] : [o])))];
  const connect = ["'self'", ...clean(origins.connectOrigins), ...MEDIA_CONNECT_ORIGINS, ...realtimeConnect].join(' ');
  const media = ["'self'", ...clean(origins.frameOrigins ?? []), ...(withRealtime || opts.blobMedia ? ['blob:'] : [])].join(' ');
  // Página de pago: los mismos orígenes en cada directiva que el Paybox necesita (cadena vacía sin ellos, así la política no cambia).
  const payment = [...new Set(clean(origins.paymentOrigins ?? []))];
  const pay = payment.length > 0 ? ` ${payment.join(' ')}` : '';
  // Solo `frame-src` y solo con la página de pago: el desafío 3DS de Cardinal al que el iframe del Paybox se navega a sí mismo.
  const payFrame = payment.length > 0 ? ` ${PAYBOX_FRAME_ORIGINS.join(' ')}` : '';
  return [
    "default-src 'self'",
    `script-src 'self' 'nonce-${nonce}' 'strict-dynamic'${pay}${opts.dev ? " 'unsafe-eval'" : ''}`,
    // Solo en la página de pago: el manejador `onclick` del botón de cerrar del Paybox, por hash (ver PAYBOX_INLINE_HANDLER_HASHES).
    ...(payment.length > 0 ? [`script-src-attr 'unsafe-hashes' ${PAYBOX_INLINE_HANDLER_HASHES.join(' ')}`] : []),
    `style-src 'self' 'nonce-${nonce}'${pay}`,
    // Atributos style="…" (React `style={{}}`, p. ej. anchos de ProgressBar): sin esto el HTML renderizado en servidor los pierde.
    "style-src-attr 'unsafe-inline'",
    `img-src ${img}${pay}`,
    `font-src 'self'${pay}`,
    `connect-src ${connect}${pay}`,
    `frame-src ${frame}${pay}${payFrame}`,
    `media-src ${media}`,
    ...(withRealtime ? ["worker-src 'self' blob:"] : []),
    `frame-ancestors ${opts.selfFraming ? "'self'" : "'none'"}`,
    "base-uri 'self'",
    `form-action 'self'${pay}`,
    "object-src 'none'",
  ].join('; ') + ';';
}

export function randomNonce(): string {
  const bytes = new Uint8Array(16);
  crypto.getRandomValues(bytes);
  return btoa(String.fromCharCode(...bytes));
}

/** Origen (scheme://host[:port]) de una URL, o '' si no parsea. */
export function originOf(url: string | undefined | null): string {
  if (!url) return '';
  try { return new URL(url).origin; } catch { return ''; }
}
