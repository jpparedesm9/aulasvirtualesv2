import type { SiteHomeAdmin } from './types';

/** Institución recién creada: borrador vacío y nada publicado nunca. El editor arranca entonces con la portada de ejemplo de su tema. */
export const isBrandNew = (initial: Pick<SiteHomeAdmin, 'draft' | 'publishedVersion'>): boolean => initial.draft.blocks.length === 0 && initial.publishedVersion === 0;
