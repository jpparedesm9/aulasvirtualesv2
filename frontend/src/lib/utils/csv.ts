/**
 * Interface: CsvRow
 *
 * CSV de matrículas (`login,role,start,end,paralelo`; cabecera opcional; separador `,` o `;`). Misma gramática que el backend
 * (`EnrolmentCsv`): la vista previa y la importación usan el endpoint JSON con las filas ya analizadas.
 */
export interface CsvRow { login: string; role?: string; start?: string; end?: string; group?: string }

/**
 * Constant: MAX_CSV_ROWS
 *
 * Tope de filas de datos que <parseEnrolmentCsv> analiza (las siguientes se ignoran).
 */
export const MAX_CSV_ROWS = 5000;

/**
 * Function: split
 *
 * Divide una línea por el separador respetando comillas dobles (`""` dentro de comillas es una comilla literal).
 */
function split(line: string, sep: string): string[] {
  const out: string[] = [];
  let cur = '';
  let quoted = false;
  for (let i = 0; i < line.length; i++) {
    const ch = line[i]!;
    if (quoted) {
      if (ch === '"' && line[i + 1] === '"') { cur += '"'; i++; } else if (ch === '"') quoted = false; else cur += ch;
    } else if (ch === '"') quoted = true;
    else if (ch === sep) { out.push(cur); cur = ''; } else cur += ch;
  }
  out.push(cur);
  return out;
}

/**
 * Function: toInstant
 *
 * `2026-03-01` → 2026-03-01T00:00:00Z; cualquier otro valor se envía tal cual (el backend valida el ISO).
 *
 * Returns:
 *
 *    El instante, o `undefined` si el valor está vacío.
 */
export function toInstant(v: string): string | undefined {
  const t = v.trim();
  if (!t) return undefined;
  return /^\d{4}-\d{2}-\d{2}$/.test(t) ? `${t}T00:00:00Z` : t;
}

/**
 * Function: parseEnrolmentCsv
 *
 * Analiza el CSV de matrículas. El separador es `;` solo si el texto tiene `;` y ninguna `,`. Si la primera línea contiene una
 * cabecera reconocida (`login`, `username`, `email`, `usuario` o `correo`) las columnas se mapean por nombre (con alias en español
 * e inglés) y esa línea se omite; sin cabecera el orden es `login,role,start,end,paralelo`.
 *
 * Parameters:
 *
 *    text - Contenido del archivo.
 *
 * Returns:
 *
 *    Hasta <MAX_CSV_ROWS> filas (<CsvRow>); las líneas vacías se descartan.
 */
export function parseEnrolmentCsv(text: string): CsvRow[] {
  const sep = text.includes(';') && !text.includes(',') ? ';' : ',';
  const lines = text.replace(/\r\n?/g, '\n').split('\n').filter((l) => l.trim() !== '');
  if (lines.length === 0) return [];
  let cols = [0, 1, 2, 3, 4];
  let start = 0;
  const first = split(lines[0]!, sep).map((c) => c.trim().toLowerCase());
  if (first.some((c) => ['login', 'username', 'email', 'usuario', 'correo'].includes(c))) {
    cols = [-1, -1, -1, -1, -1];
    first.forEach((c, i) => {
      if (['login', 'username', 'email', 'usuario', 'correo'].includes(c) && cols[0] === -1) cols[0] = i;
      else if (['role', 'rol'].includes(c)) cols[1] = i;
      else if (['start', 'inicio'].includes(c)) cols[2] = i;
      else if (['end', 'fin'].includes(c)) cols[3] = i;
      else if (['paralelo', 'group', 'grupo', 'seccion', 'section'].includes(c)) cols[4] = i;
    });
    start = 1;
  }
  const rows: CsvRow[] = [];
  for (const line of lines.slice(start, start + MAX_CSV_ROWS)) {
    const cells = split(line, sep);
    const cell = (i: number) => (i < 0 ? '' : (cells[i] ?? '').trim());
    const row: CsvRow = { login: cell(cols[0]!), role: cell(cols[1]!) || undefined, start: toInstant(cell(cols[2]!)), end: toInstant(cell(cols[3]!)) };
    const group = cell(cols[4]!);
    if (group) row.group = group;
    rows.push(row);
  }
  return rows;
}
