import { UNSUPPORTED_RAW_HTML, unsafeMarkdownLinks } from '@/lib/site/safe-url';

/** Motivo por el que el servidor rechazaría el cuerpo (solo para explicarlo antes de enviar; el servidor sigue decidiendo). */
export type BodyProblem = 'html' | 'image' | 'link';

/**
 * Comprobación previa del cuerpo ya recortado con las mismas reglas que ForumMarkdownValidator: `<` seguido de letra (HTML crudo),
 * imágenes Markdown (`![`) y enlaces fuera de la política de URLs (incluidas las referencias `]:`/`][`). `null` si no ve problema.
 */
export function bodyProblem(clean: string): BodyProblem | null {
  const unsafe = unsafeMarkdownLinks(clean);
  if (unsafe.includes(UNSUPPORTED_RAW_HTML)) return 'html';
  if (clean.includes('![')) return 'image';
  return unsafe.length > 0 ? 'link' : null;
}

/** Clave de `community.form` con el mensaje de cada problema. */
export const BODY_PROBLEM_KEY = { html: 'form.bodyHtml', image: 'form.bodyImage', link: 'form.bodyLink' } as const satisfies Record<BodyProblem, string>;
