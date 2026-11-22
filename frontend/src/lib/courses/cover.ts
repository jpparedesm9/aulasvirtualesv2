/**
 * File: courses/cover.ts
 *
 * Color de portada de los cursos y de sus unidades, determinista a partir del id o de la posición.
 */
export type Cover = 'iris' | 'sunset' | 'sky' | 'leaf' | 'coral';
const COVERS: Cover[] = ['iris', 'sunset', 'sky', 'leaf', 'coral'];
/** Degradado de portada de cada color (tarjeta de curso y tarjeta de la ficha). */
export const COVER_CLASSES: Record<Cover, string> = { iris: 'from-iris-300 to-iris-500', sunset: 'from-citrus-300 to-coral-500', sky: 'from-sky-300 to-sky-500', leaf: 'from-leaf-300 to-leaf-500', coral: 'from-coral-300 to-coral-500' };

/**
 * Function: coverFor
 *
 * Color de portada estable por curso (hash simple del id).
 */
export function coverFor(id: string): Cover {
  let h = 0;
  for (let i = 0; i < id.length; i++) h = (h * 31 + id.charCodeAt(i)) | 0;
  return COVERS[Math.abs(h) % COVERS.length]!;
}

/**
 * Function: coverForUnit
 *
 * Color de portada de una unidad: rota por su posición.
 */
export const coverForUnit = (position: number): Cover => COVERS[position % COVERS.length]!;
