'use client';
import { useFormatter, useTranslations } from 'next-intl';
import { Table, TableBody, TableCell, TableEmpty, TableHead, TableHeader, TableRow } from '@/components/ui';
import type { AuditEntry } from '@/lib/api/types';

/** 'storage.prepare_bucket' → 'storagePrepareBucket' (los puntos separan niveles en las claves de next-intl). */
const actionKey = (action: string) => action.replace(/[._](\w)/g, (_, c: string) => c.toUpperCase());
const KNOWN = new Set(['settingUpdate', 'settingClear', 'storageTest', 'storagePrepareBucket', 'bunnyTest', 'materialVideoProviderUpdate', 'videoserviceTest', 'videoserviceOriginsSync', 'videoserviceOriginsOverflow', 'videoserviceAnalysisUnavailable',
  'aiTest', 'aiModelCreate', 'aiModelUpdate', 'aiModelDelete', 'aiModelTest', 'aiAssignmentUpdate']);

export function AuditTable({ entries }: { entries: AuditEntry[] }) {
  const t = useTranslations('platformAudit');
  const format = useFormatter();
  return (
    <Table>
      <TableHeader>
        <TableRow>
          <TableHead>{t('when')}</TableHead>
          <TableHead>{t('who')}</TableHead>
          <TableHead>{t('action')}</TableHead>
          <TableHead>{t('key')}</TableHead>
          <TableHead>{t('detail')}</TableHead>
        </TableRow>
      </TableHeader>
      <TableBody>
        {entries.length === 0 ? <TableEmpty colSpan={5}>{t('empty')}</TableEmpty> : entries.map((e) => (
          <TableRow key={e.id}>
            <TableCell>{format.dateTime(new Date(e.at), { dateStyle: 'medium', timeStyle: 'short' })}</TableCell>
            <TableCell>{e.actorEmail ?? e.actor}</TableCell>
            <TableCell>{KNOWN.has(actionKey(e.action)) ? t(`actions.${actionKey(e.action)}`) : e.action}</TableCell>
            <TableCell>{e.key ?? '—'}</TableCell>
            <TableCell>{e.detail ?? '—'}</TableCell>
          </TableRow>
        ))}
      </TableBody>
    </Table>
  );
}
