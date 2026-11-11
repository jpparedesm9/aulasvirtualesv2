'use client';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { Alert, Badge, Checkbox, Table, TableBody, TableCell, TableEmpty, TableHead, TableHeader, TableRow } from '@/components/ui';
import type { ImportPreview as Preview, PreviewOutcome } from '@/lib/user-import/types';

const TONE: Record<PreviewOutcome, 'success' | 'info' | 'danger'> = { CREATE: 'success', EXISTING: 'info', ERROR: 'danger' };

/** Contadores de la vista previa, aviso si las cuentas nuevas no caben y la tabla de filas (filtrable por errores). */
export function ImportPreview({ preview }: { preview: Preview }) {
  const t = useTranslations('userImport');
  const [onlyErrors, setOnlyErrors] = useState(false);
  const { summary } = preview;
  const rows = onlyErrors ? preview.rows.filter((r) => r.outcome === 'ERROR') : preview.rows;
  // Una clave que esta versión de la interfaz no conoce se muestra tal cual antes que nada.
  const text = (group: 'problems' | 'notes', key: string) => (t.has(`${group}.${key}`) ? t(`${group}.${key}`) : key);
  const counters = [
    [t('newAccounts'), summary.newAccounts], [t('existingAccounts'), summary.existingAccounts], [t('assignments'), summary.assignments],
    [t('errorRows'), summary.errorRows], [t('freeSeats'), summary.freeSeats ?? t('unlimited')],
  ] as const;

  return (
    <div className="grid gap-6">
      <ul aria-label={t('summaryLabel')} className="grid grid-cols-2 gap-4 sm:grid-cols-5">
        {counters.map(([label, value]) => (
          <li key={label} className="grid gap-1 rounded-md bg-fill-subtle px-5 py-4">
            <span className="text-xs text-fg-muted">{label}</span>
            <span className="text-lg font-semibold tabular-nums text-fg-default">{value}</span>
          </li>
        ))}
      </ul>
      {!summary.fits ? <Alert tone="warning">{t('notFits', { freeSeats: summary.freeSeats ?? 0, newAccounts: summary.newAccounts })}</Alert>
        : summary.newAccounts + summary.existingAccounts === 0 ? <Alert tone="warning">{t('noValidRows')}</Alert> : null}
      <Checkbox id="iu-only-errors" label={t('onlyErrors')} checked={onlyErrors} onCheckedChange={setOnlyErrors} />
      {/* Región con foco para poder desplazarla con el teclado. */}
      <div role="region" aria-label={t('rowsLabel')} tabIndex={0} className="max-h-72 overflow-y-auto rounded-md focus-visible:focus-ring">
        <Table stack>
          <TableHeader>
            <TableRow><TableHead>{t('line')}</TableHead><TableHead>{t('email')}</TableHead><TableHead>{t('username')}</TableHead><TableHead>{t('result')}</TableHead></TableRow>
          </TableHeader>
          <TableBody>
            {rows.length === 0 ? <TableEmpty colSpan={4}>{t('noErrorRows')}</TableEmpty> : rows.map((r) => (
              <TableRow key={r.line}>
                <TableCell label={t('line')} className="tabular-nums">{r.line}</TableCell>
                <TableCell primary className="break-all">{r.email ?? '—'}</TableCell>
                <TableCell label={t('username')} className="font-mono text-xs">{r.username ?? '—'}</TableCell>
                <TableCell label={t('result')}>
                  <div className="grid justify-items-start gap-2">
                    <Badge tone={TONE[r.outcome]}>{t(`outcome.${r.outcome}`)}</Badge>
                    {r.problems.length + r.notes.length > 0 ? (
                      <ul className="grid gap-1 text-xs">
                        {r.problems.map((p) => <li key={p} className="text-status-danger-fg">{text('problems', p)}</li>)}
                        {r.notes.map((n) => <li key={n} className="text-fg-muted">{text('notes', n)}</li>)}
                      </ul>
                    ) : null}
                  </div>
                </TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      </div>
    </div>
  );
}
