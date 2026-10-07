import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import { Badge } from '@/components/ui/badge';
import { Table, TableBody, TableCell, TableEmpty, TableHead, TableHeader, TableRow } from '@/components/ui/table';
import type { RoleView } from '@/lib/api/types';
import { requireCapability, serverApi } from '@/lib/auth/server';

export default async function RolesPage() {
  const t = await getTranslations('admin.roles');
  const { access } = await requireCapability('/admin/roles', 'users:view');
  const roles = await serverApi<RoleView[]>('/api/tenant/roles', access);
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <Table>
        <TableHeader>
          <TableRow><TableHead>{t('code')}</TableHead><TableHead>{t('name')}</TableHead><TableHead>{t('archetype')}</TableHead></TableRow>
        </TableHeader>
        <TableBody>
          {roles.length === 0 ? <TableEmpty colSpan={3}>{t('empty')}</TableEmpty> : roles.map((r) => (
            <TableRow key={r.id}>
              <TableCell className="font-mono text-xs">{r.code}</TableCell>
              <TableCell className="font-medium">{r.name}</TableCell>
              <TableCell>{r.archetype ? <Badge tone={r.archetype === 'MANAGER' ? 'accent' : 'neutral'}>{r.archetype}</Badge> : null}</TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
    </>
  );
}
