import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import { requireCapability, serverApi } from '@/lib/auth/server';
import type { SignInView } from '@/lib/sign-in/types';
import { LazySignInForm } from './lazy-sign-in-form';

export default async function SignInPage() {
  const { data } = await requireCapability('/admin/sign-in', 'tenant:settings:manage', (access) => serverApi<SignInView>('/api/tenant/sign-in', access));
  const t = await getTranslations('admin.signIn');
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <LazySignInForm initial={data.providers} />
    </>
  );
}
