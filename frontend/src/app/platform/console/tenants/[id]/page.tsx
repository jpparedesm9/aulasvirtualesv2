import { getTranslations } from 'next-intl/server';
import { notFound } from 'next/navigation';
import { PageHeader } from '@/components/app/page-header';
import { Badge } from '@/components/ui/badge';
import { Breadcrumbs } from '@/components/ui/breadcrumbs';
import { Card } from '@/components/ui/card';
import { KeyValue } from '@/components/ui/key-value';
import type { DesignerAccessDto, MeetingsDto, NexoraSettings, PlatformHoldDto, RealtimeKitSettings, TenantInfo, TenantQuotaDto, VideoProviderDto } from '@/lib/api/types';
import { requireSession, serverApi } from '@/lib/auth/server';
import { LOCALE_NAMES, isLocale } from '@/lib/i18n/locale';
import { STATUS_TONE } from '../tenant-status';
import { nexoraConnected } from './nexora-connected';
import { TenantDesignerCard } from './tenant-designer-card';
import { TenantMaintenanceCard } from './tenant-maintenance-card';
import { TenantMeetingsCard } from './tenant-meetings-card';
import { TenantQuotaCard } from './tenant-quota-card';
import { TenantVideoCard } from './tenant-video-card';

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const localeName = (l: string) => (isLocale(l) ? LOCALE_NAMES[l] : l);

export default async function TenantDetailPage({ params }: { params: Promise<{ id: string }> }) {
  const { id } = await params;
  if (!UUID.test(id)) notFound();
  const t = await getTranslations('platform');
  const tc = await getTranslations('common');
  const { data: [tenant, quota, video, meetings, rtk, nexora, hold, designer] } = await requireSession(`/console/tenants/${id}`, (access) => Promise.all([
    serverApi<TenantInfo>(`/api/platform/tenants/${id}`, access),
    // The quota is secondary: if it fails, the page goes on and the card shows the notice.
    serverApi<TenantQuotaDto>(`/api/platform/tenants/${id}/quota`, access).catch(() => null),
    // The video provider is secondary too: if it fails, the card says so.
    serverApi<VideoProviderDto>(`/api/platform/tenants/${id}/video-provider`, access).catch(() => null),
    // Meetings: if the state fails the card says so; if the platform settings fail it is treated as not configured (it can only be turned off).
    serverApi<MeetingsDto>(`/api/platform/tenants/${id}/meetings`, access).catch(() => null),
    serverApi<RealtimeKitSettings>('/api/platform/settings/realtimekit', access).catch(() => null),
    serverApi<NexoraSettings>('/api/platform/settings/nexora', access).catch(() => null),
    // The maintenance hold is secondary too: if it fails, the card says so.
    serverApi<PlatformHoldDto>(`/api/platform/tenants/${id}/maintenance`, access).catch(() => null),
    // The class designer switch is secondary too: if it fails, the card says so.
    serverApi<DesignerAccessDto>(`/api/platform/tenants/${id}/designer`, access).catch(() => null),
  ]));
  return (
    <>
      <PageHeader title={tenant.name} description={t('tenantDetail')}
        breadcrumbs={<Breadcrumbs ariaLabel={tc('breadcrumbs')} items={[{ label: t('tenants'), href: '/console/tenants' }, { label: tenant.name }]} />} />
      <Card>
        <KeyValue columns={2} items={[
          { label: t('name'), value: tenant.name },
          { label: t('slug'), value: <span className="font-mono">{tenant.slug}</span> },
          { label: t('status'), value: <Badge tone={STATUS_TONE[tenant.status] ?? 'neutral'} dot>{t(`status${tenant.status}`)}</Badge> },
          { label: t('defaultLocale'), value: localeName(tenant.defaultLocale) },
          { label: t('locales'), value: tenant.supportedLocales.map(localeName).join(', ') },
          { label: t('host'), value: tenant.primaryHostname },
          { label: t('id'), value: <span className="break-all font-mono text-xs">{tenant.id}</span> },
        ]} />
      </Card>
      <div className="mt-7"><TenantQuotaCard tenantId={tenant.id} initial={quota} /></div>
      <div className="mt-7"><TenantVideoCard tenantId={tenant.id} initial={video} /></div>
      <div className="mt-7"><TenantMeetingsCard tenantId={tenant.id} configured={rtk?.configured ?? false} nexoraConfigured={nexoraConnected(nexora)} initial={meetings} /></div>
      <div className="mt-7"><TenantDesignerCard tenantId={tenant.id} initial={designer} /></div>
      <div className="mt-7"><TenantMaintenanceCard tenantId={tenant.id} initial={hold} /></div>
    </>
  );
}
