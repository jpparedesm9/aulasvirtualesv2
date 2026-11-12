import { requireCapability, serverApi } from '@/lib/auth/server';
import type { TemplateView } from '@/lib/certificates/types';
import { LazyCertificatesAdminView } from './lazy';

export default async function CertificatesAdminPage() {
  const { data: templates } = await requireCapability('/admin/certificates', 'certificate:manage', (access) => serverApi<TemplateView[]>('/api/tenant/certificate-templates', access));
  return <LazyCertificatesAdminView initial={templates} />;
}
