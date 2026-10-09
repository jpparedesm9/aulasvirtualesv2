// Política de URLs de la portada. Espejo de SiteUrlPolicy (backend): cualquier cambio aquí debe reflejarse allí.
// Solo `https://host...` (esquema sin distinguir mayúsculas) o una ruta interna que empieza por una única `/`.

export const MAX_URL_LENGTH = 2048;
const HTTPS = 'https://';

export const UNSUPPORTED_REFERENCE_DEFINITION = ']: (reference definitions are not supported)';
export const UNSUPPORTED_REFERENCE_LINK = '][ (reference-style links are not supported)';
export const UNSUPPORTED_RAW_HTML = '< (raw HTML is not supported)';

const CONTROL_OR_SPACE = /[\u0000- \u007f-\u009f\p{Z}\p{Cc}\p{Cf}]/u;

function isControlOrSpace(c: string): boolean {
  return CONTROL_OR_SPACE.test(c);
}

export function isSafeUrl(url: string | null | undefined): boolean {
  if (url == null || url.length === 0 || url.length > MAX_URL_LENGTH) return false;
  for (let i = 0; i < url.length; i++) {
    const c = url[i]!;
    if (isControlOrSpace(c) || c === '\\') return false;
  }
  if (url[0] === '/') return url.length === 1 || url[1] !== '/';
  if (url.length <= HTTPS.length || url.slice(0, HTTPS.length).toLowerCase() !== HTTPS) return false;
  const rest = url.slice(HTTPS.length);
  let end = rest.length;
  for (const sep of ['/', '?', '#']) {
    const idx = rest.indexOf(sep);
    if (idx >= 0 && idx < end) end = idx;
  }
  return validAuthority(rest.slice(0, end));
}

/** `host[:puerto]`: etiquetas alfanuméricas con guiones internos separadas por puntos (sin vacías) y puerto 1-65535. */
function validAuthority(authority: string): boolean {
  let host = authority;
  const colon = authority.indexOf(':');
  if (colon >= 0) {
    host = authority.slice(0, colon);
    const port = authority.slice(colon + 1);
    if (port.length === 0 || port.length > 5 || !/^[0-9]+$/.test(port)) return false;
    const n = Number(port);
    if (n < 1 || n > 65535) return false;
  }
  if (host.length === 0 || host.length > 253) return false;
  let labelStart = 0;
  for (let i = 0; i <= host.length; i++) {
    if (i === host.length || host[i] === '.') {
      const len = i - labelStart;
      if (len === 0 || len > 63 || host[labelStart] === '-' || host[i - 1] === '-') return false;
      labelStart = i + 1;
    } else if (!/[A-Za-z0-9-]/.test(host[i]!)) {
      return false;
    }
  }
  return true;
}

const LOOPBACK_HTTP = 'http://';

/**
 * URL de un activo (imagen) para mostrar: lo que admite `isSafeUrl` y, además, `http://` SOLO hacia el propio equipo (localhost, 127.0.0.1,
 * [::1] y `*.localhost`, con o sin puerto, sin credenciales). Es el almacenamiento de desarrollo (MinIO/moto); cualquier otro http se rechaza.
 */
export function safeAssetUrl(url: string | null | undefined): string | null {
  if (url == null) return null;
  if (isSafeUrl(url)) return url;
  if (url.length > MAX_URL_LENGTH || url.slice(0, LOOPBACK_HTTP.length).toLowerCase() !== LOOPBACK_HTTP) return null;
  for (let i = 0; i < url.length; i++) if (isControlOrSpace(url[i]!) || url[i] === '\\') return null;
  const rest = url.slice(LOOPBACK_HTTP.length);
  let end = rest.length;
  for (const sep of ['/', '?', '#']) {
    const idx = rest.indexOf(sep);
    if (idx >= 0 && idx < end) end = idx;
  }
  const match = /^(localhost|127\.0\.0\.1|\[::1\]|[a-z0-9-]+(?:\.[a-z0-9-]+)*\.localhost)(?::([0-9]{1,5}))?$/i.exec(rest.slice(0, end));
  if (!match) return null;
  if (match[2] !== undefined && (Number(match[2]) < 1 || Number(match[2]) > 65535)) return null;
  return url;
}

/** URL segura para un `href` (botones, enlaces del pie...) o `null`: el llamador muestra entonces solo el texto. */
export function safeHref(url: string | null | undefined): string | null {
  return isSafeUrl(url) ? (url as string) : null;
}

/**
 * Destino de un enlace Markdown: además de `isSafeUrl`, sin `&` ni `\` (entidades o escapes que un renderizador
 * podría decodificar a otra cosa, p. ej. `/&#47;evil.example`).
 */
export function safeMarkdownHref(url: string | null | undefined): string | null {
  if (url == null || url.includes('&') || url.includes('\\')) return null;
  return safeHref(url);
}

function check(dest: string, bad: Set<string>): void {
  if (safeMarkdownHref(dest) === null) bad.add(dest.length > 80 ? dest.slice(0, 80) : dest);
}

const isAsciiLetter = (c: string): boolean => (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
const isDigit = (c: string): boolean => c >= '0' && c <= '9';
const isLinkSpace = (c: string): boolean => c === ' ' || c === '\t' || c === '\n' || c === '\r';

/**
 * Destinos de los enlaces Markdown que no son seguros y marcas no admitidas (referencias, HTML crudo, autoenlaces).
 * Escáner lineal, sin expresiones regulares sobre el texto del usuario. Espejo de SiteUrlPolicy.unsafeMarkdownLinks.
 */
export function unsafeMarkdownLinks(markdown: string | null | undefined): string[] {
  if (!markdown) return [];
  const bad = new Set<string>();
  scanUnsupported(markdown, bad);
  scanInline(markdown, bad);
  scanReferenceDefinitions(markdown, bad);
  scanAutolinks(markdown, bad);
  return [...bad];
}

function scanUnsupported(s: string, bad: Set<string>): void {
  const n = s.length;
  for (let i = 0; i < n; i++) {
    const c = s[i]!;
    if (c === ']' && i + 1 < n) {
      const next = s[i + 1]!;
      if (next === ':') bad.add(UNSUPPORTED_REFERENCE_DEFINITION);
      else if (next === '[') bad.add(UNSUPPORTED_REFERENCE_LINK);
    } else if (c === '<' && i + 1 < n) {
      const next = s[i + 1]!;
      if (isAsciiLetter(next) || next === '/' || next === '!' || next === '?') bad.add(UNSUPPORTED_RAW_HTML);
    }
  }
}

function scanInline(s: string, bad: Set<string>): void {
  const n = s.length;
  for (let i = 0; i + 1 < n; i++) {
    if (s[i] !== ']' || s[i + 1] !== '(') continue;
    const start = i + 2;
    const limit = Math.min(n, start + MAX_URL_LENGTH + 1);
    let depth = 1;
    let end = -1;
    for (let j = start; j < limit; j++) {
      const c = s[j]!;
      if (c === '\\') {
        j++;
        continue;
      }
      if (c === '(') depth++;
      else if (c === ')' && --depth === 0) {
        end = j;
        break;
      }
    }
    if (end < 0 || end - start > MAX_URL_LENGTH) {
      bad.add('unterminated or too long link destination');
      continue;
    }
    check(destinationOf(s, start, end), bad);
  }
}

function destinationOf(s: string, from: number, to: number): string {
  let i = from;
  while (i < to && isLinkSpace(s[i]!)) i++;
  if (i < to && s[i] === '<') {
    const close = s.indexOf('>', i + 1);
    return close >= 0 && close < to ? s.slice(i + 1, close) : s.slice(i + 1, to);
  }
  let e = i;
  while (e < to && !isLinkSpace(s[e]!)) e++;
  return s.slice(i, e);
}

function scanReferenceDefinitions(s: string, bad: Set<string>): void {
  const n = s.length;
  let lineStart = 0;
  while (lineStart <= n) {
    let lineEnd = lineStart;
    while (lineEnd < n && s[lineEnd] !== '\n' && s[lineEnd] !== '\r') lineEnd++;
    const p = skipBlockPrefixes(s, lineStart, lineEnd);
    if (p < lineEnd && s[p] === '[') referenceDefinition(s, p, lineEnd, bad);
    lineStart = lineEnd + 1;
  }
}

function skipBlockPrefixes(s: string, start: number, end: number): number {
  let p = start;
  while (p < end) {
    const c = s[p]!;
    if (c === ' ' || c === '\t' || c === '>') {
      p++;
      continue;
    }
    if ((c === '-' || c === '*' || c === '+') && (p + 1 >= end || s[p + 1] === ' ' || s[p + 1] === '\t')) {
      p++;
      continue;
    }
    if (isDigit(c)) {
      let q = p;
      while (q < end && isDigit(s[q]!) && q - p < 10) q++;
      if (q < end && (s[q] === '.' || s[q] === ')') && (q + 1 >= end || s[q + 1] === ' ' || s[q + 1] === '\t')) {
        p = q + 1;
        continue;
      }
    }
    break;
  }
  return p;
}

function referenceDefinition(s: string, open: number, lineEnd: number, bad: Set<string>): void {
  const limit = Math.min(lineEnd, open + MAX_URL_LENGTH);
  let close = -1;
  for (let j = open + 1; j < limit; j++) {
    const c = s[j]!;
    if (c === '\\') {
      j++;
      continue;
    }
    if (c === ']') {
      close = j;
      break;
    }
  }
  if (close < 0 || close + 1 >= s.length || s[close + 1] !== ':') return;
  const start = close + 2;
  const n = s.length;
  const limitDest = Math.min(n, start + MAX_URL_LENGTH + 1);
  let i = start;
  while (i < limitDest && isLinkSpace(s[i]!)) i++;
  if (i >= limitDest) {
    if (i - start > MAX_URL_LENGTH) bad.add('unterminated or too long link destination');
    return;
  }
  let e = i;
  if (s[i] === '<') {
    e = i + 1;
    while (e < limitDest && s[e] !== '>' && s[e] !== '\n') e++;
    check(s.slice(i + 1, Math.min(e, limitDest)), bad);
  } else {
    while (e < limitDest && !isLinkSpace(s[e]!)) e++;
    if (e - i > MAX_URL_LENGTH) bad.add('unterminated or too long link destination');
    else check(s.slice(i, e), bad);
  }
}

function scanAutolinks(s: string, bad: Set<string>): void {
  const n = s.length;
  for (let i = 0; i < n; i++) {
    if (s[i] !== '<') continue;
    let j = i + 1;
    if (j >= n || !isAsciiLetter(s[j]!)) continue;
    const limit = Math.min(n, j + MAX_URL_LENGTH + 1);
    let scheme = true;
    let hasColon = false;
    while (j < limit) {
      const c = s[j]!;
      if (c === '>' || c === '<' || isLinkSpace(c) || c <= ' ') break;
      if (c === ':') hasColon = true;
      else if (scheme && !hasColon && !(isAsciiLetter(c) || isDigit(c) || c === '+' || c === '.' || c === '-')) scheme = false;
      j++;
    }
    if (j < limit && s[j] === '>' && hasColon && scheme) check(s.slice(i + 1, j), bad);
  }
}
