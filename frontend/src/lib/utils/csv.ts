/**
 * Interface: CsvRow
 *
 * Enrolment CSV (`login,role,start,end,paralelo`; optional header; separator `,` or `;`). Same grammar as the backend
 * (`EnrolmentCsv`): the preview and the import use the JSON endpoint with the rows already parsed.
 */
export interface CsvRow { login: string; role?: string; start?: string; end?: string; group?: string }

/**
 * Constant: MAX_CSV_ROWS
 *
 * Cap on data rows that <parseEnrolmentCsv> parses (the following ones are ignored).
 */
export const MAX_CSV_ROWS = 5000;

/**
 * Function: split
 *
 * Splits a line by the separator respecting double quotes (`""` inside quotes is a literal quote).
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
 * `2026-03-01` → 2026-03-01T00:00:00Z; any other value is sent as is (the backend validates the ISO).
 *
 * Returns:
 *
 *    The instant, or `undefined` if the value is empty.
 */
export function toInstant(v: string): string | undefined {
  const t = v.trim();
  if (!t) return undefined;
  return /^\d{4}-\d{2}-\d{2}$/.test(t) ? `${t}T00:00:00Z` : t;
}

/**
 * Function: parseEnrolmentCsv
 *
 * Parses the enrolment CSV. The separator is `;` only if the text has `;` and no `,`. If the first line contains a recognized
 * header (`login`, `username`, `email`, `usuario` or `correo`) the columns are mapped by name (with aliases in Spanish
 * and English) and that line is skipped; without a header the order is `login,role,start,end,paralelo`.
 *
 * Parameters:
 *
 *    text - File contents.
 *
 * Returns:
 *
 *    Up to <MAX_CSV_ROWS> rows (<CsvRow>); empty lines are discarded.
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
