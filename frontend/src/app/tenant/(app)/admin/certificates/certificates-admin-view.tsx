'use client';
import { useTranslations } from 'next-intl';
import { PageHeader } from '@/components/app/page-header';
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui';
import type { TemplateView } from '@/lib/certificates/types';
import { IssuedList } from './issued-list';
import { TemplatesList } from './templates-list';

/** Administración de certificados de la institución: plantillas y lo emitido (capacidad `certificate:manage`). */
export function CertificatesAdminView({ initial }: { initial: TemplateView[] }) {
  const t = useTranslations('certificates.admin');
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <Tabs defaultValue="templates">
        <TabsList aria-label={t('tabsLabel')}>
          <TabsTrigger value="templates">{t('templatesTab')}</TabsTrigger>
          <TabsTrigger value="issued">{t('issuedTab')}</TabsTrigger>
        </TabsList>
        <TabsContent value="templates"><TemplatesList initial={initial} /></TabsContent>
        <TabsContent value="issued"><IssuedList /></TabsContent>
      </Tabs>
    </>
  );
}
