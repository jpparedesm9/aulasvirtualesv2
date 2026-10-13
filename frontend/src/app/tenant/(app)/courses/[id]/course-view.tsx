'use client';
import { useSearchParams } from 'next/navigation';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { PageHeader } from '@/components/app/page-header';
import { Badge, Breadcrumbs, Link, Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui';
import type { CategoryDto, CourseAccess, CourseDto, SelfOption } from '@/lib/api/types';
import { useApiQuery } from '@/lib/api/hooks';
import { ContentTab } from './content/content-tab';
import { MethodsPanel } from './methods-panel';
import { Overview } from './overview';
import { ParticipantsPanel } from './participants-panel';
import { SettingsPanel } from './settings-panel';

export function CourseView({ course: initial, caps, categories, selfOptions, myRoles }: { course: CourseDto; caps: CourseAccess; categories: CategoryDto[]; selfOptions: SelfOption[]; myRoles: string[] }) {
  const t = useTranslations('courses');
  const tc = useTranslations('common');
  const tn = useTranslations('nav');
  const { data: course = initial } = useApiQuery<CourseDto>(['course', initial.id], `tenant/courses/${initial.id}`, { initialData: initial });
  const showPeople = caps.canViewEnrolments;
  const showContent = caps.canUpdate || myRoles.length > 0;
  // La pestaña va en la dirección (`?tab=`): «atrás» desde un participante, un foro o el aula vuelve a la misma pestaña, y se puede enlazar.
  const tabs = [showContent && 'content', 'overview', showPeople && 'participants', showPeople && 'methods', caps.canUpdate && 'settings'].filter((v): v is string => !!v);
  const fallback = showContent ? 'content' : 'overview';
  const asked = useSearchParams().get('tab');
  const [tab, setTab] = useState(asked && tabs.includes(asked) ? asked : fallback);
  const changeTab = (next: string) => {
    setTab(next);
    const url = new URL(window.location.href);
    if (next === fallback) url.searchParams.delete('tab'); else url.searchParams.set('tab', next);
    window.history.replaceState(window.history.state, '', url);
  };
  return (
    <>
      <PageHeader
        breadcrumbs={<Breadcrumbs items={[{ label: tn('courses'), href: '/courses' }, { label: course.shortName }]} ariaLabel={tc('breadcrumbs')} />}
        title={<span className="inline-flex flex-wrap items-center gap-4">{course.fullName}{course.visible ? null : <Badge tone="warning">{t('hidden')}</Badge>}</span>}
        description={course.shortName}
        actions={showContent ? <Link variant="button" buttonVariant="secondary" href={`/courses/${encodeURIComponent(course.id)}/community`}>{t('tabCommunity')}</Link> : undefined} />
      <Tabs value={tab} onValueChange={changeTab}>
        <TabsList aria-label={t('tabsLabel')}>
          {showContent ? <TabsTrigger value="content">{t('tabContent')}</TabsTrigger> : null}
          <TabsTrigger value="overview">{t('tabOverview')}</TabsTrigger>
          {showPeople ? <TabsTrigger value="participants">{t('tabParticipants')}</TabsTrigger> : null}
          {showPeople ? <TabsTrigger value="methods">{t('tabMethods')}</TabsTrigger> : null}
          {caps.canUpdate ? <TabsTrigger value="settings">{t('tabSettings')}</TabsTrigger> : null}
        </TabsList>
        {showContent ? <TabsContent value="content"><ContentTab courseId={course.id} canEdit={caps.canUpdate} /></TabsContent> : null}
        <TabsContent value="overview"><Overview course={course} selfOptions={selfOptions} myRoles={myRoles} /></TabsContent>
        {showPeople ? <TabsContent value="participants"><ParticipantsPanel courseId={course.id} canManage={caps.canManageEnrolments} /></TabsContent> : null}
        {showPeople ? <TabsContent value="methods"><MethodsPanel courseId={course.id} canConfigure={caps.canConfigureEnrolments} /></TabsContent> : null}
        {caps.canUpdate ? <TabsContent value="settings"><SettingsPanel course={course} categories={categories} canDelete={caps.canDelete} /></TabsContent> : null}
      </Tabs>
    </>
  );
}
