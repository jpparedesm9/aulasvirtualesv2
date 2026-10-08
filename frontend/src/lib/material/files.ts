/** Tipos de archivo del material (mismo listado que `AssetTypePolicy.COURSE_MATERIAL` del backend). */
const EXT_TYPES: Record<string, string> = {
  pdf: 'application/pdf',
  doc: 'application/msword', docx: 'application/vnd.openxmlformats-officedocument.wordprocessingml.document',
  xls: 'application/vnd.ms-excel', xlsx: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
  ppt: 'application/vnd.ms-powerpoint', pptx: 'application/vnd.openxmlformats-officedocument.presentationml.presentation',
  odt: 'application/vnd.oasis.opendocument.text', ods: 'application/vnd.oasis.opendocument.spreadsheet', odp: 'application/vnd.oasis.opendocument.presentation',
  txt: 'text/plain', csv: 'text/csv', md: 'text/markdown', zip: 'application/zip',
  mp3: 'audio/mpeg', m4a: 'audio/mp4', ogg: 'audio/ogg', wav: 'audio/wav', weba: 'audio/webm',
  png: 'image/png', jpg: 'image/jpeg', jpeg: 'image/jpeg', gif: 'image/gif', webp: 'image/webp', svg: 'image/svg+xml',
};
const VIDEO_EXT = new Set(['mp4', 'mov', 'm4v', 'webm', 'mkv', 'avi', 'wmv']);
const INLINE = new Set(['application/pdf', 'image/png', 'image/jpeg', 'image/gif', 'image/webp', 'text/plain', 'audio/mpeg', 'audio/mp4', 'audio/ogg', 'audio/wav', 'audio/webm']);
export const MATERIAL_CONTENT_TYPES: ReadonlySet<string> = new Set([...Object.values(EXT_TYPES), 'application/x-zip-compressed']);

const base = (ct: string) => ct.split(';')[0]!.trim().toLowerCase();

export function extensionOf(name: string): string {
  const i = name.lastIndexOf('.');
  return i <= 0 ? '' : name.slice(i + 1).toLowerCase();
}

/** Tipo declarado por el navegador o, si no lo da (o da octet-stream), el de la extensión. */
export function contentTypeOf(file: Pick<File, 'name' | 'type'>): string {
  const t = base(file.type || '');
  if (t && t !== 'application/octet-stream') return t;
  return EXT_TYPES[extensionOf(file.name)] ?? '';
}

export function isVideoFile(file: Pick<File, 'name' | 'type'>): boolean {
  return base(file.type || '').startsWith('video/') || VIDEO_EXT.has(extensionOf(file.name));
}

export function isAllowedMaterialType(contentType: string): boolean { return MATERIAL_CONTENT_TYPES.has(base(contentType)); }

export function canShowInline(contentType: string): boolean { return INLINE.has(base(contentType)); }

export function titleFromFilename(name: string): string {
  const stem = name.replace(/\.[^.]+$/, '');
  const title = stem.replace(/[_-]+/g, ' ').replace(/\s+/g, ' ').trim();
  return (title || name).slice(0, 255);
}

const YT_HOSTS = new Set(['youtube.com', 'www.youtube.com', 'm.youtube.com']);
/** Longitud máxima de un enlace (igual que `LinkPolicy` del backend). */
const MAX_URL_LENGTH = 2048;
const YT_ID = /^[A-Za-z0-9_-]{11}$/;

/** Mismo análisis que `YouTubeLinks`/`LinkPolicy` del backend: hosts oficiales, sin credenciales ni puerto, id de 11 caracteres. */
export function youTubeId(raw: string): string | null {
  if (raw.trim().length > MAX_URL_LENGTH) return null;
  let u: URL;
  try { u = new URL(raw.trim()); } catch { return null; }
  if (!/^https?:$/.test(u.protocol) || u.username || u.password || u.port) return null;
  const host = u.hostname.toLowerCase();
  let id: string | null = null;
  if (host === 'youtu.be') id = u.pathname.split('/')[1] ?? null;
  else if (YT_HOSTS.has(host)) {
    if (u.pathname === '/watch') id = u.searchParams.get('v');
    else id = /^\/(?:embed|shorts|live|v)\/([^/]+)/.exec(u.pathname)?.[1] ?? null;
  }
  return id && YT_ID.test(id) ? id : null;
}

export type UrlKind = 'youtube' | 'link' | 'invalid';

/** Un enlace de YouTube se inserta como vídeo; cualquier otro http(s) es un enlace (spec §6). */
export function classifyUrl(raw: string): UrlKind {
  if (raw.trim().length > MAX_URL_LENGTH) return 'invalid';
  if (youTubeId(raw)) return 'youtube';
  try {
    const u = new URL(raw.trim());
    return /^https?:$/.test(u.protocol) && u.hostname && !u.username && !u.password && !u.port ? 'link' : 'invalid';
  } catch { return 'invalid'; }
}

export function hostOf(url: string): string {
  try { return new URL(url).hostname; } catch { return url; }
}
