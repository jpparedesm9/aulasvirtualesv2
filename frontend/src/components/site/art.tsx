import type { ReactNode } from 'react';
import type { SiteStyle } from '@/lib/site/styles';
import { cn } from '@/lib/utils/cn';

// Arte de relleno de la portada: ocupa el lugar de una imagen que aún no se subió (héroe, texto con imagen, programas). Es SVG puro con
// los colores del tema por clases (la CSP no admite `style` en línea) y cubre el marco (`slice`), así que vale para cualquier proporción.
// Cada tema tiene su motivo; la semilla (id del bloque y posición) da variaciones para que dos tarjetas seguidas no sean iguales.

const W = 480;
const H = 600;

/** Entero estable a partir de un texto. */
function hash(seed: string): number {
  let h = 2166136261;
  for (let i = 0; i < seed.length; i++) h = Math.imul(h ^ seed.charCodeAt(i), 16777619);
  return Math.abs(h);
}

type ArtProps = { v: number };

/** Cuaderno: hoja rayada con margen, un sol de acento y arcos a tinta. */
function Aulas({ v }: ArtProps) {
  const lines = Array.from({ length: 21 }, (_, i) => 24 + i * 28);
  const cx = [330, 300, 350][v % 3]!;
  const cy = [200, 250, 170][v % 3]!;
  return (
    <>
      <rect width={W} height={H} className="fill-accent-soft" />
      {lines.map((y) => <line key={y} x1="0" x2={W} y1={y} y2={y} className="stroke-accent/20" strokeWidth="1.5" />)}
      <line x1="64" x2="64" y1="0" y2={H} className="stroke-accent/45" strokeWidth="2" />
      <circle cx={cx} cy={cy} r="150" className="fill-accent" />
      <circle cx={cx - 190} cy={cy + 250} r="118" fill="none" className="stroke-fg-primary" strokeWidth="2.5" />
      <circle cx={cx - 190} cy={cy + 250} r="78" fill="none" className="stroke-fg-primary/60" strokeWidth="2" />
      <path d={`M ${W - 210} ${H} A 150 150 0 0 1 ${W + 90} ${H}`} className="fill-fg-primary" />
      <rect x={cx - 40} y={cy + 190} width="150" height="18" rx="9" className="fill-accent/35" />
      <rect x={cx - 40} y={cy + 222} width="96" height="18" rx="9" className="fill-accent/25" />
    </>
  );
}

/** Institucional: bandas diagonales de luz sobre el color de marca y la fachada de un edificio con columnas. */
function Aurora({ v }: ArtProps) {
  const shift = [0, 60, -50][v % 3]!;
  const columns = Array.from({ length: 6 }, (_, i) => 98 + i * 52);
  return (
    <>
      <rect width={W} height={H} className="fill-accent" />
      <polygon points={`${-80 + shift},${H} ${180 + shift},0 ${300 + shift},0 ${40 + shift},${H}`} className="fill-white/10" />
      <polygon points={`${120 + shift},${H} ${380 + shift},0 ${430 + shift},0 ${170 + shift},${H}`} className="fill-white/15" />
      <polygon points={`${260 + shift},${H} ${520 + shift},0 ${640 + shift},0 ${380 + shift},${H}`} className="fill-black/10" />
      <circle cx={[380, 110, 360][v % 3]} cy="120" r="54" className="fill-white/20" />
      <g className="fill-white/25">
        <polygon points={`70,${H - 250} ${W / 2},${H - 330} ${W - 70},${H - 250}`} />
        <rect x="70" y={H - 246} width={W - 140} height="16" />
        {columns.map((x) => <rect key={x} x={x} y={H - 222} width="24" height="170" rx="3" />)}
        <rect x="50" y={H - 52} width={W - 100} height="20" />
        <rect x="30" y={H - 32} width={W - 60} height="32" />
      </g>
    </>
  );
}

/** Claustro: una arcada de piedra con ventanas en arco y un sol bajo. */
function Campus({ v }: ArtProps) {
  const count = [4, 3, 5][v % 3]!;
  const gap = 18;
  const width = (W - 60 - gap * (count - 1)) / count;
  const top = 210;
  return (
    <>
      <rect width={W} height={H} className="fill-accent-soft" />
      <circle cx={[W / 2, 120, 360][v % 3]} cy="150" r="70" className="fill-status-xp/40" />
      <rect x="0" y={top - 26} width={W} height={H - top + 26} className="fill-accent/15" />
      {Array.from({ length: count }, (_, i) => {
        const x = 30 + i * (width + gap);
        const r = width / 2;
        const inner = r - 12;
        return (
          <g key={i}>
            <path d={`M ${x} ${H} V ${top + r} A ${r} ${r} 0 0 1 ${x + width} ${top + r} V ${H} Z`} className="fill-accent" />
            <path d={`M ${x + 12} ${H - 70} V ${top + r + 6} A ${inner} ${inner} 0 0 1 ${x + width - 12} ${top + r + 6} V ${H - 70} Z`} className={i % 2 === v % 2 ? 'fill-bg-app' : 'fill-accent-soft'} />
            <line x1={x + r} x2={x + r} y1={top + r - inner + 10} y2={H - 70} className="stroke-accent/50" strokeWidth="3" />
          </g>
        );
      })}
      <rect x="0" y={H - 70} width={W} height="70" className="fill-accent" />
      <rect x="0" y={H - 82} width={W} height="8" className="fill-accent/60" />
    </>
  );
}

/** Laboratorio: retícula de puntos con nodos conectados y un anillo de órbita. */
function Slate({ v }: ArtProps) {
  const dots: ReactNode[] = [];
  for (let y = 18; y < H; y += 30) for (let x = 18; x < W; x += 30) dots.push(<circle key={`${x}-${y}`} cx={x} cy={y} r="1.6" className="fill-border-strong/70" />);
  const sets = [
    [[78, 138], [228, 108], [348, 228], [258, 378], [108, 318], [378, 468], [168, 498]],
    [[408, 108], [258, 168], [138, 258], [228, 408], [378, 348], [78, 468], [318, 528]],
    [[108, 78], [318, 138], [408, 288], [258, 318], [108, 408], [288, 498], [438, 468]],
  ] as const;
  const nodes = sets[v % 3]!;
  const edges = [[0, 1], [1, 2], [2, 3], [3, 4], [4, 0], [3, 5], [4, 6], [1, 3]] as const;
  return (
    <>
      <rect width={W} height={H} className="fill-bg-sunken" />
      {dots}
      <circle cx={W / 2} cy={H / 2} r="190" fill="none" className="stroke-accent/30" strokeWidth="1.5" strokeDasharray="4 8" />
      <circle cx={W / 2} cy={H / 2} r="120" fill="none" className="stroke-accent/20" strokeWidth="1.5" />
      {edges.map(([a, b]) => <line key={`${a}-${b}`} x1={nodes[a]![0]} y1={nodes[a]![1]} x2={nodes[b]![0]} y2={nodes[b]![1]} className="stroke-accent/60" strokeWidth="1.5" />)}
      {nodes.map(([x, y], i) => (
        <g key={i}>
          <circle cx={x} cy={y} r={i === 3 ? 16 : 9} className={i === 3 ? 'fill-accent' : 'fill-bg-app stroke-accent'} strokeWidth="2.5" />
        </g>
      ))}
      <rect x="1" y="1" width={W - 2} height={H - 2} fill="none" className="stroke-border-default" strokeWidth="2" />
    </>
  );
}

/** Taller: sol grande, colinas onduladas y confeti redondo. */
function Sunset({ v }: ArtProps) {
  const sx = [300, 170, 330][v % 3]!;
  const confetti = [[60, 90, 10], [410, 70, 7], [380, 300, 12], [90, 260, 6], [230, 60, 8], [440, 200, 5]] as const;
  return (
    <>
      <rect width={W} height={H} className="fill-accent-soft" />
      <circle cx={sx} cy="250" r="140" className="fill-status-xp/70" />
      <circle cx={sx} cy="250" r="96" className="fill-status-xp" />
      <path d={`M 0 ${H - 200} C 120 ${H - 280}, 220 ${H - 140}, 330 ${H - 220} S 470 ${H - 260}, ${W} ${H - 230} V ${H} H 0 Z`} className="fill-accent/45" />
      <path d={`M 0 ${H - 120} C 100 ${H - 190}, 260 ${H - 60}, 360 ${H - 140} S 460 ${H - 160}, ${W} ${H - 130} V ${H} H 0 Z`} className="fill-accent" />
      {confetti.map(([x, y, r], i) => <circle key={i} cx={x} cy={y} r={r} className={i % 2 ? 'fill-accent' : 'fill-status-xp'} />)}
      <path d="M 40 160 q 20 -20 40 0 t 40 0 t 40 0" fill="none" className="stroke-accent" strokeWidth="5" strokeLinecap="round" />
    </>
  );
}

const ART: Record<SiteStyle, (p: ArtProps) => ReactNode> = { aulas: Aulas, aurora: Aurora, campus: Campus, slate: Slate, sunset: Sunset };

/**
 * Ilustración decorativa del tema que llena su contenedor. Oculta a lectores de pantalla. `align` elige qué franja se ve cuando el marco es
 * más ancho que el arte (`bottom` para marcos apaisados en los que importa el suelo del motivo, como la portada 3:1 del campus de muestra).
 */
export function SiteArt({ style, seed, className, align = 'center' }: { style: SiteStyle; seed: string; className?: string; align?: 'center' | 'bottom' }) {
  const Art = ART[style];
  return (
    <svg viewBox={`0 0 ${W} ${H}`} preserveAspectRatio={align === 'bottom' ? 'xMidYMax slice' : 'xMidYMid slice'} aria-hidden focusable="false" data-site-art={style} className={cn('block size-full', className)}>
      {/* Una de cada dos semillas se dibuja en espejo: más variedad entre tarjetas vecinas con el mismo motivo. */}
      {(hash(seed) >> 3) % 2 === 1 ? <g transform={`translate(${W} 0) scale(-1 1)`}><Art v={hash(seed) % 3} /></g> : <Art v={hash(seed) % 3} />}
    </svg>
  );
}
