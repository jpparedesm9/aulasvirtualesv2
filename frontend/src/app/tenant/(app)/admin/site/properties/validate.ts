import { useMemo } from 'react';
import type { ZodIssue } from 'zod';
import { createSiteContentSchema, type SiteSchemaOptions } from '@/lib/site/schema';
import type { SiteBlock, SiteContent } from '@/lib/site/types';

export type ValidationContext = SiteSchemaOptions;

/** Un incidente del esquema con la ruta relativa al bloque (`props.title.es`). */
export type BlockIssue = ZodIssue;

const schemas = new Map<string, ReturnType<typeof createSiteContentSchema>>();

function schemaFor({ defaultLocale, locales }: ValidationContext) {
  // Si el idioma por defecto no figura entre los idiomas, el esquema lanzaría al renderizar: se añade.
  const all = [...new Set([defaultLocale, ...locales])];
  const key = `${defaultLocale}|${all.join(',')}`;
  let schema = schemas.get(key);
  if (!schema) {
    schema = createSiteContentSchema({ defaultLocale, locales: all });
    schemas.set(key, schema);
  }
  return schema;
}

/** Incidentes del esquema del servidor aplicado a un documento de un solo bloque; rutas relativas al bloque. */
export function validateBlock(block: SiteBlock, ctx: ValidationContext): BlockIssue[] {
  const result = schemaFor(ctx).safeParse({ schemaVersion: 1, blocks: [block] });
  if (result.success) return [];
  return result.error.issues
    .filter((i) => i.path[0] === 'blocks' && i.path[1] === 0)
    .map((i) => ({ ...i, path: i.path.slice(2) }));
}

export interface EditorValidity {
  /** El documento entero pasa el esquema: se puede guardar sin recibir un 422. */
  valid: boolean;
  /** Ids de los bloques con algún error, en el orden del documento. */
  invalidBlockIds: string[];
  /** Problema del documento entero (tamaño, número de bloques...): `tooLarge`, `tooManyBlocks` o `invalid`; null si no hay. */
  documentError: string | null;
}

export function validateContent(content: SiteContent, ctx: ValidationContext): EditorValidity {
  const result = schemaFor(ctx).safeParse(content);
  if (result.success) return { valid: true, invalidBlockIds: [], documentError: null };
  const indexes = new Set<number>();
  let documentError: string | null = null;
  for (const issue of result.error.issues) {
    if (issue.path[0] === 'blocks' && typeof issue.path[1] === 'number') indexes.add(issue.path[1]);
    else if (documentError === null) documentError = issue.message.startsWith('document exceeds') ? 'tooLarge' : issue.code === 'too_big' && issue.path[0] === 'blocks' ? 'tooManyBlocks' : 'invalid';
  }
  const invalidBlockIds = [...indexes].sort((a, b) => a - b).map((i) => content.blocks[i]?.id).filter((id): id is string => id !== undefined);
  return { valid: false, invalidBlockIds, documentError };
}

/** Validez de TODO el documento; el autoguardado se pausa mientras `valid` sea falso (T16). */
export function useEditorValidity(content: SiteContent, ctx: ValidationContext): EditorValidity {
  const localesKey = ctx.locales.join(',');
  // eslint-disable-next-line react-hooks/exhaustive-deps -- `localesKey` representa el contenido de `ctx.locales`
  return useMemo(() => validateContent(content, { defaultLocale: ctx.defaultLocale, locales: ctx.locales }), [content, ctx.defaultLocale, localesKey]);
}
