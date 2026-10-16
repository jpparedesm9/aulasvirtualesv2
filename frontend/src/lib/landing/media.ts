/**
 * Contenido configurable de la landing que depende de material real. `null` = todavía no existe y el diseño se adapta:
 * la sección o el bloque correspondiente se omite o pasa a su versión sin imagen (nunca queda un hueco ni un marcador).
 *
 * Imágenes: los archivos van en `frontend/public/landing/` y se referencian con su ruta pública (`/landing/<archivo>`).
 * Solo fotos con derechos de uso. El texto alternativo vive en `messages/*.json` (`landing`).
 */
export interface Photo { src: string; width: number; height: number }

export type LandingSlot =
  | 'previewCover' // portada del campus de muestra del hero; se recorta a 3:1 (la cara, en el cuarto superior)
  | 'segColegios' | 'segUniversidades' | 'segEmpresas' | 'segAcademias'; // 4:3, 1600×1200 · fotos por tipo de institución

export const LANDING_IMAGES: Record<LandingSlot, Photo | null> = {
  previewCover: { src: '/landing/hero.webp', width: 752, height: 1152 },
  segColegios: null,
  segUniversidades: null,
  segEmpresas: null,
  segAcademias: null,
};

/** Correo de contacto comercial. Con valor, aparece la sección «Precios» con botón `mailto:`. Sin valor, no hay sección. */
export const CONTACT_EMAIL: string | null = null;

export interface Testimonial { quote: string; name: string; role: string; organization: string; photo: Photo | null }

/** Testimonio real con permiso firmado. `null` = no se muestra la sección. */
export const TESTIMONIAL: Testimonial | null = null;
