import { z } from 'zod';
import { HOSTNAME_RE } from '@/lib/utils/hostname';

/**
 * Directorio público de instituciones (contrato `GET /api/public/directory`).
 * Solo aparecen las instituciones cuyo administrador marcó «Mostrar en el directorio público».
 * `kind` coincide con `community.kind` (V16): SCHOOL, COMPANY o GENERAL.
 */
export const DIRECTORY_KINDS = ['SCHOOL', 'COMPANY', 'GENERAL'] as const;
export type DirectoryKind = (typeof DIRECTORY_KINDS)[number];
export type DirectoryFilter = 'all' | DirectoryKind;

const itemSchema = z.object({
  name: z.string().min(1).max(200),
  hostname: z.string().regex(HOSTNAME_RE),
  city: z.string().max(120).nullish(),
  kind: z.enum(DIRECTORY_KINDS).catch('GENERAL'),
  courseCount: z.number().int().min(0).nullish(),
  /** Portada (16:9) y logo de la institución: solo https. */
  coverUrl: z.url({ protocol: /^https$/ }).nullish(),
  logoUrl: z.url({ protocol: /^https$/ }).nullish(),
});
const responseSchema = z.object({ items: z.array(z.unknown()) });

export interface DirectoryItem {
  name: string;
  hostname: string;
  city: string | null;
  kind: DirectoryKind;
  courseCount: number | null;
  coverUrl: string | null;
  logoUrl: string | null;
}

/** Valida la respuesta: los elementos defectuosos se descartan en lugar de romper la portada. Nunca lanza. */
export function parseDirectory(raw: unknown): DirectoryItem[] {
  const top = responseSchema.safeParse(raw);
  if (!top.success) return [];
  const out: DirectoryItem[] = [];
  for (const candidate of top.data.items) {
    const parsed = itemSchema.safeParse(candidate);
    if (parsed.success) {
      const v = parsed.data;
      out.push({ name: v.name.trim(), hostname: v.hostname, city: v.city?.trim() || null, kind: v.kind, courseCount: v.courseCount ?? null, coverUrl: v.coverUrl ?? null, logoUrl: v.logoUrl ?? null });
    }
  }
  return out;
}

const norm = (s: string) => s.toLowerCase().normalize('NFD').replace(/[̀-ͯ]/g, '');

/** Filtro del buscador: por tipo y por texto (nombre o ciudad, sin acentos ni mayúsculas). */
export function filterDirectory(items: readonly DirectoryItem[], filter: DirectoryFilter, query: string): DirectoryItem[] {
  const q = norm(query).trim();
  return items.filter((i) => (filter === 'all' || i.kind === filter) && (!q || norm(`${i.name} ${i.city ?? ''}`).includes(q)));
}

/** Datos de muestra SOLO para `next dev` cuando el backend aún no expone el directorio. Nunca se usan en producción. */
export const SAMPLE_DIRECTORY: DirectoryItem[] = [
  { name: 'Unidad Educativa Santa Lucía', hostname: 'santa-lucia.aulasvirtuales.cloud', city: 'Cuenca', kind: 'SCHOOL', courseCount: 24, coverUrl: null, logoUrl: null },
  { name: 'Instituto Superior Quilago', hostname: 'quilago.aulasvirtuales.cloud', city: 'Quito', kind: 'SCHOOL', courseCount: 31, coverUrl: null, logoUrl: null },
  { name: 'Colegio Técnico Río Verde', hostname: 'rio-verde.aulasvirtuales.cloud', city: 'Riobamba', kind: 'SCHOOL', courseCount: 18, coverUrl: null, logoUrl: null },
  { name: 'Universidad Andina del Sur', hostname: 'andina-sur.aulasvirtuales.cloud', city: 'Loja', kind: 'SCHOOL', courseCount: 47, coverUrl: null, logoUrl: null },
  { name: 'Logística Austral S.A.', hostname: 'logistica-austral.aulasvirtuales.cloud', city: 'Machala', kind: 'COMPANY', courseCount: 9, coverUrl: null, logoUrl: null },
  { name: 'Grupo Hotelero Pacífico', hostname: 'hotelero-pacifico.aulasvirtuales.cloud', city: 'Salinas', kind: 'COMPANY', courseCount: 8, coverUrl: null, logoUrl: null },
  { name: 'Academia Cumbre Idiomas', hostname: 'cumbre.aulasvirtuales.cloud', city: 'Guayaquil', kind: 'GENERAL', courseCount: 12, coverUrl: null, logoUrl: null },
  { name: 'Centro de Formación Aurora', hostname: 'aurora.aulasvirtuales.cloud', city: 'Manta', kind: 'GENERAL', courseCount: 15, coverUrl: null, logoUrl: null },
];
