'use client';
import { ChevronDown, Settings2 } from 'lucide-react';
import { useSearchParams } from 'next/navigation';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { PageHeader } from '@/components/app/page-header';
import { Badge, Breadcrumbs, Button, DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuTrigger, Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui';
import type { CategoryDto, CourseAccess, CourseDto, SelfOption } from '@/lib/api/types';
import { useApiQuery } from '@/lib/api/hooks';
import type { SpaceInfo } from '@/lib/community/types';
import { LazyCalendarTab } from './calendar/lazy';
import { LazyWall } from './community/lazy';
import { ContentTab } from './content/content-tab';
import { CourseRail } from './course-rail';
import { MethodsPanel } from './methods-panel';
import { Overview } from './overview';
import { ParticipantsPanel } from './participants-panel';
import { SettingsPanel } from './settings-panel';

type Tab = 'community' | 'content' | 'calendar' | 'participants' | 'overview';
type Manage = 'methods' | 'settings';

/**
 * Ficha del curso al estilo de Skool: la comunidad es la portada (pestaña por defecto), el aula y el resto van en pestañas horizontales
 * y lo administrativo (métodos de matrícula, ajustes) cuelga del menú «Gestionar» a la derecha, como paneles fuera de las pestañas.
 * La columna derecha lleva la tarjeta del curso con el progreso propio.
 */
export function CourseView({ course: initial, caps, categories, selfOptions, myRoles, space, timezone, canEditProfile = false }: { course: CourseDto; caps: CourseAccess; categories: CategoryDto[]; selfOptions: SelfOption[]; myRoles: string[]; /** `null`: el usuario no puede ver la comunidad de este curso (no hay pestaña). */ space: SpaceInfo | null; /** Zona del usuario leída en el servidor (`UTC` si el perfil no tiene): el calendario pinta las horas en ella desde el primer render. */ timezone: string; /** `users:manage`: puede cambiar su zona en /profile (aviso de UTC). */ canEditProfile?: boolean }) {
  const t = useTranslations('courses');
  const tc = useTranslations('common');
  const tn = useTranslations('nav');
  const { data: course = initial } = useApiQuery<CourseDto>(['course', initial.id], `tenant/courses/${initial.id}`, { initialData: initial });
  const showPeople = caps.canViewEnrolments;
  const showContent = caps.canUpdate || myRoles.length > 0;
  const tabs = [space && 'community', showContent && 'content', showContent && 'calendar', showPeople && 'participants', 'overview'].filter((v): v is Tab => !!v);
  const manage = [showPeople && 'methods', caps.canUpdate && 'settings'].filter((v): v is Manage => !!v);
  const allowed: string[] = [...tabs, ...manage];
  const fallback = tabs[0]!;
  // La pestaña va en la dirección (`?tab=`): «atrás» desde un participante, un tema o el aula vuelve a la misma pestaña, y se puede enlazar.
  const asked = useSearchParams().get('tab');
  const [tab, setTab] = useState<string>(asked && allowed.includes(asked) ? asked : fallback);
  const changeTab = (next: string) => {
    setTab(next);
    const url = new URL(window.location.href);
    if (next === fallback) url.searchParams.delete('tab'); else url.searchParams.set('tab', next);
    window.history.replaceState(window.history.state, '', url);
  };
  const managing = manage.includes(tab as Manage) ? (tab as Manage) : null;
  const manageLabel = (m: Manage) => (m === 'methods' ? t('tabMethods') : t('tabSettings'));
  const categoryName = categories.find((c) => c.id === course.categoryId)?.name ?? null;
  return (
    <>
      <PageHeader
        breadcrumbs={<Breadcrumbs items={[{ label: tn('courses'), href: '/courses' }, { label: course.shortName }]} ariaLabel={tc('breadcrumbs')} />}
        title={<span className="inline-flex flex-wrap items-center gap-4">{course.fullName}{course.visible ? null : <Badge tone="warning">{t('hidden')}</Badge>}</span>}
        description={course.shortName} />
      <div className="grid gap-7 xl:grid-cols-[minmax(0,1fr)_var(--rail-width)] xl:items-start">
        <div className="min-w-0">
          <Tabs value={managing ? '' : tab} onValueChange={changeTab}>
            <div className="flex flex-wrap items-center justify-between gap-4">
              <TabsList aria-label={t('tabsLabel')}>
                {space ? <TabsTrigger value="community">{t('tabCommunity')}</TabsTrigger> : null}
                {showContent ? <TabsTrigger value="content">{t('tabContent')}</TabsTrigger> : null}
                {showContent ? <TabsTrigger value="calendar">{t('tabCalendar')}</TabsTrigger> : null}
                {showPeople ? <TabsTrigger value="participants">{t('tabParticipants')}</TabsTrigger> : null}
                <TabsTrigger value="overview">{t('tabOverview')}</TabsTrigger>
              </TabsList>
              {manage.length > 0 ? (
                <DropdownMenu>
                  <DropdownMenuTrigger asChild>
                    <Button variant={managing ? 'strong' : 'secondary'} leading={<Settings2 className="size-icon" aria-hidden strokeWidth={1.75} />} trailing={<ChevronDown className="size-icon-sm" aria-hidden strokeWidth={1.75} />}>
                      {t('manage')}
                    </Button>
                  </DropdownMenuTrigger>
                  <DropdownMenuContent align="end">
                    {manage.map((m) => <DropdownMenuItem key={m} onSelect={() => changeTab(m)}>{manageLabel(m)}</DropdownMenuItem>)}
                  </DropdownMenuContent>
                </DropdownMenu>
              ) : null}
            </div>
            {space ? <TabsContent value="community"><LazyWall courseId={course.id} initialSpace={space} /></TabsContent> : null}
            {showContent ? <TabsContent value="content"><ContentTab courseId={course.id} canEdit={caps.canUpdate} /></TabsContent> : null}
            {showContent ? <TabsContent value="calendar"><LazyCalendarTab courseId={course.id} canEdit={caps.canUpdate} canEditProfile={canEditProfile} timezone={timezone} /></TabsContent> : null}
            {showPeople ? <TabsContent value="participants"><ParticipantsPanel courseId={course.id} canManage={caps.canManageEnrolments} /></TabsContent> : null}
            <TabsContent value="overview"><Overview course={course} selfOptions={selfOptions} myRoles={myRoles} /></TabsContent>
          </Tabs>
          {managing ? (
            // El panel de métodos trae su propio h2; el de ajustes, no.
            <section aria-label={manageLabel(managing)} className="mt-6 grid gap-6">
              {managing === 'settings' ? <h2 className="text-lg font-semibold tracking-tight text-fg-primary">{manageLabel(managing)}</h2> : null}
              {managing === 'methods' ? <MethodsPanel courseId={course.id} canConfigure={caps.canConfigureEnrolments} /> : <SettingsPanel course={course} categories={categories} canDelete={caps.canDelete} />}
            </section>
          ) : null}
        </div>
        <CourseRail course={course} categoryName={categoryName} myRoles={myRoles} canUpdate={caps.canUpdate} timezone={timezone} className="order-first xl:order-none xl:sticky xl:top-[calc(var(--topbar-height)+1.75rem)]" />
      </div>
    </>
  );
}
