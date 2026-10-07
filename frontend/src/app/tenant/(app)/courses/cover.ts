export type Cover = 'iris' | 'sunset' | 'sky' | 'leaf' | 'coral';
const COVERS: Cover[] = ['iris', 'sunset', 'sky', 'leaf', 'coral'];

/** Color de portada estable por curso (hash simple del id). */
export function coverFor(id: string): Cover {
  let h = 0;
  for (let i = 0; i < id.length; i++) h = (h * 31 + id.charCodeAt(i)) | 0;
  return COVERS[Math.abs(h) % COVERS.length]!;
}
