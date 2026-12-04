import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import type { DocumentTestList } from '@/lib/api/types';
import { requireSession, serverApi } from '@/lib/auth/server';
import { OcrTestPanel } from './ocr-test-panel';

export default async function OcrTestPage() {
  const t = await getTranslations('platformDocuments');
  const { data } = await requireSession('/console/settings/ocr-test', (access) => serverApi<DocumentTestList>('/api/platform/documents/tests', access));
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <OcrTestPanel initial={data} />
    </>
  );
}
