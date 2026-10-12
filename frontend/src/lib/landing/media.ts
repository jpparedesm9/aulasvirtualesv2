/**
 * Contenido configurable de la landing que depende de material real. `null` = todavía no existe y el diseño se adapta:
 * la sección o el bloque correspondiente se omite o pasa a una versión de solo texto (nunca queda un hueco ni un marcador).
 *
 * Imágenes: los archivos van en `frontend/public/landing/` y se referencian con su ruta pública (`/landing/<archivo>`).
 * Solo fotos con derechos de uso y capturas de campus reales. El texto alternativo vive en `messages/*.json` (`landing`).
 */
export interface Photo { src: string; width: number; height: number }

export type LandingSlot =
  | 'heroPortrait' // 4:5, 1600×2000 · retrato real de una docente o directivo
  | 'productCatalog' // 16:10, 2880×1800 · captura real del catálogo de un campus
  | 'stepName' | 'stepTheme' | 'stepInvite' // 4:3, 1200×900 · capturas de los 3 pasos
  | 'benefitCourse' | 'benefitEnroll' | 'benefitCatalog' // 5:4, 1500×1200 · capturas de curso, matrícula y categorías
  | 'segColegios' | 'segUniversidades' | 'segEmpresas' | 'segAcademias' // 4:3, 1600×1200 · fotos por tipo de institución
  | 'ctaTeam'; // 4:3, 1600×1200 · foto de equipo para el cierre

export const LANDING_IMAGES: Record<LandingSlot, Photo | null> = {
  heroPortrait: { src: '/landing/hero.webp', width: 752, height: 1152 },
  productCatalog: null,
  stepName: null,
  stepTheme: null,
  stepInvite: null,
  benefitCourse: null,
  benefitEnroll: null,
  benefitCatalog: null,
  segColegios: null,
  segUniversidades: null,
  segEmpresas: null,
  segAcademias: null,
  ctaTeam: null,
};

/** Correo de contacto comercial. Con valor, aparece la sección «Precios» con botón `mailto:`. Sin valor, no hay sección. */
export const CONTACT_EMAIL: string | null = null;

export interface Testimonial { quote: string; name: string; role: string; organization: string; photo: Photo | null }

/** Testimonio real con permiso firmado. `null` = no se muestra la sección. */
export const TESTIMONIAL: Testimonial | null = null;
