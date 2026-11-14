/**
 * La ruta pedida dentro del paquete → la clave de R2. Es el contrato de `%XX` de `LaunchPaths.decodeStrict` (backend, R15), para que un
 * `href` que el backend dio por bueno sea exactamente el archivo que aquí se sirve:
 *
 * 1. se parte por `/` y cada segmento se decodifica **una sola vez**: `%XX` con dos dígitos `[0-9A-Fa-f]` es un byte; `+` es `+`; un `%`
 *    sin dos dígitos detrás invalida la ruta; los demás caracteres valen sus bytes UTF-8;
 * 2. los bytes de cada segmento tienen que ser UTF-8 válido;
 * 3. ya decodificado, un segmento vacío (también al final: `x/`), `.`, `..`, o con `/`, `\` o un carácter de control (U+0000–U+001F,
 *    U+007F–U+009F) invalida la ruta;
 * 4. el resultado se normaliza a NFC, como las rutas del `.zip`.
 */
export interface PackageRef { tenantId: string; packageId: string }

const HEX = /^[0-9A-Fa-f]{2}$/;
const FORBIDDEN = /[\/\\\u0000-\u001f\u007f-\u009f]/;
const encoder = new TextEncoder();
const strictUtf8 = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true });   // como Java: un BOM inicial se conserva

function decodeSegment(segment: string): string | null {
  if (!segment.includes('%')) return segment;
  const bytes: number[] = [];
  for (let i = 0; i < segment.length; ) {
    if (segment[i] === '%') {
      const hex = segment.slice(i + 1, i + 3);
      if (!HEX.test(hex)) return null;
      bytes.push(parseInt(hex, 16));
      i += 3;
    } else {
      const cp = segment.codePointAt(i)!;
      const ch = String.fromCodePoint(cp);
      bytes.push(...encoder.encode(ch));
      i += ch.length;
    }
  }
  try {
    return strictUtf8.decode(new Uint8Array(bytes));
  } catch {
    return null;
  }
}

/** Los segmentos decodificados de la ruta, o `null` si no vale. */
export function decodeStrict(path: string): string[] | null {
  if (!path) return null;
  const out: string[] = [];
  for (const segment of path.split('/')) {
    const decoded = decodeSegment(segment);
    if (decoded === null || decoded === '' || decoded === '.' || decoded === '..' || FORBIDDEN.test(decoded)) return null;
    out.push(decoded);
  }
  return out.join('/').normalize('NFC').split('/');
}

/** `t/<tenant>/scorm/<packageId>/<ruta decodificada>`, o `null` si la ruta sale del paquete o no vale. */
export function objectKey(ref: PackageRef, path: string): string | null {
  const segments = decodeStrict(path);
  return segments && `t/${ref.tenantId}/scorm/${ref.packageId}/${segments.join('/')}`;
}

/**
 * La ruta de la entrada en la caché del borde: `/_s/<tenant>/<packageId>/<ruta>`, sin el token (es por persona) y con una sola escritura
 * por archivo (cada segmento decodificado y vuelto a codificar con `encodeURIComponent`).
 */
export function cachePath(ref: PackageRef, path: string): string | null {
  const segments = decodeStrict(path);
  return segments && `/_s/${ref.tenantId}/${ref.packageId}/${segments.map(encodeURIComponent).join('/')}`;
}
