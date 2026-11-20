import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import { requireCapability, serverApi } from '@/lib/auth/server';
import type { GradingScheme, GradingTemplate } from '@/lib/gradebook/types';
import { SchemeForm } from './scheme-form';
import { TemplateEditor } from './template-editor';

/** «Calificación» de la institución (`tenant:settings:manage`): el esquema (escala, mínima, equivalencias) y la plantilla de estructura. */
export default async function GradingPage() {
  const { data: [scheme, template] } = await requireCapability('/admin/grading', 'tenant:settings:manage', (access) => Promise.all([
    serverApi<GradingScheme>('/api/tenant/grading/scheme', access),
    serverApi<GradingTemplate>('/api/tenant/grading/template', access),
  ]));
  const t = await getTranslations('gradebook.admin');
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <div className="grid gap-8">
        <SchemeForm initial={scheme} />
        <TemplateEditor initial={template} />
      </div>
    </>
  );
}
