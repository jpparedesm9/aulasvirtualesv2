import type { ReactNode } from 'react';

export interface MonthlyBarsDatum { key: string; label: string; value: number }

const BAR = 24;
const GAP = 10;
const H = 120;

/**
 * Barras mensuales en SVG con los tokens del tema (R14: no hay biblioteca de gráficos en el proyecto). Los valores negativos se pintan
 * como barra vacía; la tabla `sr-only` lleva los importes exactos para lectores de pantalla. `caption` es un texto visible bajo el gráfico
 * (aclara qué mide la serie).
 */
export function MonthlyBars({ label, data, format, columns, caption }: {
  label: string; data: MonthlyBarsDatum[]; format: (v: number) => string; columns: { month: string; value: string }; caption?: ReactNode;
}) {
  const max = Math.max(1, ...data.map((d) => d.value));
  const width = data.length * (BAR + GAP);
  return (
    <figure className="grid gap-4">
      <svg role="img" aria-label={label} viewBox={`0 0 ${width} ${H + 18}`} className="h-44 w-full">
        <line x1={0} x2={width} y1={H} y2={H} className="stroke-border-subtle" strokeWidth={1} />
        {data.map((d, i) => {
          const h = Math.round((Math.max(0, d.value) / max) * (H - 4));
          return (
            <rect key={d.key} data-bar x={i * (BAR + GAP) + GAP / 2} y={H - h} width={BAR} height={h} rx={3} className="fill-accent">
              <title>{`${d.label}: ${format(d.value)}`}</title>
            </rect>
          );
        })}
        {data.map((d, i) => (
          <text key={`label-${d.key}`} x={i * (BAR + GAP) + GAP / 2 + BAR / 2} y={H + 13} textAnchor="middle" className="fill-fg-muted text-2xs" aria-hidden>{d.label}</text>
        ))}
      </svg>
      {caption ? <figcaption className="text-xs text-fg-muted">{caption}</figcaption> : null}
      <table className="sr-only">
        <caption>{label}</caption>
        <thead><tr><th scope="col">{columns.month}</th><th scope="col">{columns.value}</th></tr></thead>
        <tbody>{data.map((d) => <tr key={d.key}><td>{d.label}</td><td>{format(d.value)}</td></tr>)}</tbody>
      </table>
    </figure>
  );
}
