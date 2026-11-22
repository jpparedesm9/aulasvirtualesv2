/**
 * File: courses/cover.ts
 *
 * Cover color of courses and their units, deterministic from the id or the position.
 */
export type Cover = 'iris' | 'sunset' | 'sky' | 'leaf' | 'coral';
const COVERS: Cover[] = ['iris', 'sunset', 'sky', 'leaf', 'coral'];
/** Cover gradient of each color (course card and detail-page card). */
export const COVER_CLASSES: Record<Cover, string> = { iris: 'from-iris-300 to-iris-500', sunset: 'from-citrus-300 to-coral-500', sky: 'from-sky-300 to-sky-500', leaf: 'from-leaf-300 to-leaf-500', coral: 'from-coral-300 to-coral-500' };

/**
 * Function: coverFor
 *
 * Stable cover color per course (simple hash of the id).
 */
export function coverFor(id: string): Cover {
  let h = 0;
  for (let i = 0; i < id.length; i++) h = (h * 31 + id.charCodeAt(i)) | 0;
  return COVERS[Math.abs(h) % COVERS.length]!;
}

/**
 * Function: coverForUnit
 *
 * Cover color of a unit: rotates by its position.
 */
export const coverForUnit = (position: number): Cover => COVERS[position % COVERS.length]!;
