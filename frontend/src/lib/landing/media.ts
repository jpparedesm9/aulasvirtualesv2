/**
 * Imágenes de la landing. `null` = todavía no hay imagen y el diseño se adapta (nunca queda un hueco ni un marcador).
 * Los archivos van en `frontend/public/landing/` y se referencian aquí con su ruta pública (`/landing/<archivo>`).
 * Solo fotos con derechos de uso y capturas de campus reales.
 */
export interface Photo { src: string; alt: string; width: number; height: number }

/** Retrato del hero (vertical, ideal 4:5; la página lo recorta a 5:4 en tablet). Sin leyenda: es solo imagen de portada. */
export const HERO_IMAGE: Photo | null = {
  src: '/landing/hero.webp',
  alt: 'Docente con una tablet en el aula de su colegio',
  width: 752,
  height: 1152,
};

/** Captura real de un campus (16:10, mínimo 2400×1500) que se muestra en un marco de navegador bajo el hero. */
export const PRODUCT_SHOT: Photo | null = null;
