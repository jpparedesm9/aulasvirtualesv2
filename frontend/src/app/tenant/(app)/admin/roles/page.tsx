import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import { Badge } from '@/components/ui/badge';
import { Table, TableBody, TableCell, TableEmpty, TableHead, TableHeader, TableRow } from '@/components/ui/table';
import type { RoleView } from '@/lib/api/types';
import { requireCapability, serverApi } from '@/lib/auth/server';

export default async function RolesPage() {
  const { data: roles } = await requireCapability('/admin/roles', 'users:view', (access) => serverApi<RoleView[]>('/api/tenant/roles', access));
  const t = await getTranslations('admin.roles');
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <Table stack>
        <TableHeader>
          <TableRow><TableHead>{t('code')}</TableHead><TableHead>{t('name')}</TableHead><TableHead>{t('archetype')}</TableHead></TableRow>
        </TableHeader>
        <TableBody>
          {roles.length === 0 ? <TableEmpty colSpan={3}>{t('empty')}</TableEmpty> : roles.map((r) => (
            <TableRow key={r.id}>
              <TableCell primary className="font-mono text-xs">{r.code}</TableCell>
              <TableCell label={t('name')} className="font-medium">{r.name}</TableCell>
              <TableCell label={t('archetype')}>{r.archetype ? <Badge tone={r.archetype === 'MANAGER' ? 'accent' : 'neutral'}>{r.archetype}</Badge> : null}</TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
    </>
  );
}
