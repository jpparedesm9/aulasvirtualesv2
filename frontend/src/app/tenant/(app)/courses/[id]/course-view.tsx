'use client';
import { ChevronDown, Settings2 } from 'lucide-react';
import { useSearchParams } from 'next/navigation';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { PageHeader } from '@/components/app/page-header';
import { ReadOnlyNotice } from '@/components/app/read-only-notice';
import { Badge, Breadcrumbs, Button, buttonVariants, DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuTrigger, Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui';
import { AppLink } from '@/components/ui/app-link';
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
 * Ficha del curso: Unidades es la portada (pestaña por defecto para quien ve contenido; si no, la comunidad y, sin ella, «Acerca de»),
 * el resto va en pestañas horizontales y lo administrativo (métodos de matrícula, ajustes) cuelga del menú «Gestionar» a la derecha, como paneles fuera de las pestañas.
 * La columna derecha lleva la tarjeta del curso con el progreso propio.
 * Con el periodo cerrado (`readOnly`) el servidor ya rebaja `CourseAccess` (sin ajustes ni acciones de escritura); aquí se añade el aviso y
 * «Gestionar» pierde también los métodos de matrícula (no se pueden cambiar), pero conserva el enlace a los paralelos, que se consultan.
 */
export function CourseView({ course: initial, caps, categories, selfOptions, myRoles, isStudent = false, space, timezone }: { course: CourseDto; caps: CourseAccess; categories: CategoryDto[]; selfOptions: SelfOption[]; myRoles: string[]; /** Algún rol del usuario en el curso es de arquetipo estudiante: «Mis notas» en la cabecera. */ isStudent?: boolean; /** `null`: el usuario no puede ver la comunidad de este curso (no hay pestaña). */ space: SpaceInfo | null; /** Zona del usuario leída en el servidor (`UTC` si el perfil no tiene): el calendario pinta las horas en ella desde el primer render. */ timezone: string }) {
  const t = useTranslations('courses');
  const tc = useTranslations('common');
  const tn = useTranslations('nav');
  const tg = useTranslations('groups');
  const tcert = useTranslations('certificates');
  const tgb = useTranslations('gradebook');
  const tq = useTranslations('quiz.bank');
  const { data: course = initial } = useApiQuery<CourseDto>(['course', initial.id], `tenant/courses/${initial.id}`, { initialData: initial });
  const showPeople = caps.canViewEnrolments;
  const readOnly = course.readOnly;
  // Configurar el certificado exige editar el curso; ver la lista y dar el visto bueno, emitir: cualquiera de las dos abre la pantalla.
  const showCertificates = caps.canIssueCertificates || caps.canUpdate;
  // «Calificaciones»: calificar, ver todas las notas o administrar el libro (estructura, publicar, cerrar). Lecturas: no bajan con el periodo.
  const showGrades = caps.canGrade || caps.canViewAllGrades || caps.canUpdate;
  // El estudiante tiene «Mis notas» en la misma ruta (la página decide qué vista ve cada uno).
  const gradesHref = `/courses/${encodeURIComponent(initial.id)}/grades`;
  // «Banco de preguntas» (`course:update`): consultarlo es una lectura, sigue al permiso real y no baja con el periodo cerrado.
  const showBank = caps.canViewAsEditor || caps.canUpdate;
  // Ver el contenido es una lectura: no baja con el periodo cerrado (`canViewAsEditor`), aunque editarlo sí (`canUpdate`).
  const showContent = caps.canViewAsEditor || myRoles.length > 0;
  const tabs = [showContent && 'content', space && 'community', showContent && 'calendar', showPeople && 'participants', 'overview'].filter((v): v is Tab => !!v);
  const manage = [showPeople && !readOnly && 'methods', caps.canUpdate && 'settings'].filter((v): v is Manage => !!v);
  const allowed: string[] = [...tabs, ...manage];
  const fallback: Tab = showContent ? 'content' : space ? 'community' : 'overview';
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
  const wide = tab === 'calendar' && !managing;
  const categoryName = categories.find((c) => c.id === course.categoryId)?.name ?? null;
  return (
    <>
      <PageHeader
        breadcrumbs={<Breadcrumbs items={[{ label: tn('courses'), href: '/courses' }, { label: course.shortName }]} ariaLabel={tc('breadcrumbs')} />}
        title={<span className="inline-flex flex-wrap items-center gap-4">{course.fullName}{course.visible ? null : <Badge tone="warning">{t('hidden')}</Badge>}</span>}
        description={course.shortName}
        actions={showGrades || isStudent ? <AppLink href={gradesHref} className={buttonVariants({ variant: 'secondary' })}>{showGrades ? tgb('title') : tgb('mine.title')}</AppLink> : undefined} />
      {readOnly ? <ReadOnlyNotice className="mb-7" /> : null}
      {/* En «Calendario» no hay columna derecha: la tarjeta del curso le quitaba ancho a la vista y al minicalendario. */}
      <div className={wide ? 'grid gap-7' : 'grid gap-7 xl:grid-cols-[minmax(0,1fr)_var(--rail-width)] xl:items-start'}>
        <div className="min-w-0">
          <Tabs value={managing ? '' : tab} onValueChange={changeTab}>
            <div className="flex flex-wrap items-center justify-between gap-4">
              <TabsList aria-label={t('tabsLabel')}>
                {showContent ? <TabsTrigger value="content">{t('tabContent')}</TabsTrigger> : null}
                {space ? <TabsTrigger value="community">{t('tabCommunity')}</TabsTrigger> : null}
                {showContent ? <TabsTrigger value="calendar">{t('tabCalendar')}</TabsTrigger> : null}
                {showPeople ? <TabsTrigger value="participants">{t('tabParticipants')}</TabsTrigger> : null}
                <TabsTrigger value="overview">{t('tabOverview')}</TabsTrigger>
              </TabsList>
              {showPeople || showCertificates || showGrades || showBank || manage.length > 0 ? (
                <DropdownMenu>
                  <DropdownMenuTrigger asChild>
                    <Button variant={managing ? 'strong' : 'secondary'} leading={<Settings2 className="size-icon" aria-hidden strokeWidth={1.75} />} trailing={<ChevronDown className="size-icon-sm" aria-hidden strokeWidth={1.75} />}>
                      {t('manage')}
                    </Button>
                  </DropdownMenuTrigger>
                  <DropdownMenuContent align="end">
                    {manage.includes('methods') ? <DropdownMenuItem onSelect={() => changeTab('methods')}>{manageLabel('methods')}</DropdownMenuItem> : null}
                    {/* Los paralelos son una subruta (no un panel): no pesan en la ficha del curso. */}
                    {showPeople ? <DropdownMenuItem asChild><AppLink href={`/courses/${encodeURIComponent(course.id)}/groups`}>{tg('title')}</AppLink></DropdownMenuItem> : null}
                    {showGrades ? <DropdownMenuItem asChild><AppLink href={gradesHref}>{tgb('title')}</AppLink></DropdownMenuItem> : null}
                    {showBank ? <DropdownMenuItem asChild><AppLink href={`/courses/${encodeURIComponent(course.id)}/questions`}>{tq('title')}</AppLink></DropdownMenuItem> : null}
                    {showCertificates ? <DropdownMenuItem asChild><AppLink href={`/courses/${encodeURIComponent(course.id)}/certificates`}>{tcert('title')}</AppLink></DropdownMenuItem> : null}
                    {manage.includes('settings') ? <DropdownMenuItem onSelect={() => changeTab('settings')}>{manageLabel('settings')}</DropdownMenuItem> : null}
                  </DropdownMenuContent>
                </DropdownMenu>
              ) : null}
            </div>
            {showContent ? <TabsContent value="content"><ContentTab courseId={course.id} canEdit={caps.canUpdate} viewAsEditor={caps.canViewAsEditor} timezone={timezone} /></TabsContent> : null}
            {space ? <TabsContent value="community"><LazyWall courseId={course.id} initialSpace={space} /></TabsContent> : null}
            {showContent ? <TabsContent value="calendar"><LazyCalendarTab courseId={course.id} canEdit={caps.canUpdate} timezone={timezone} /></TabsContent> : null}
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
        {wide ? null : <CourseRail course={course} categoryName={categoryName} myRoles={myRoles} viewAsEditor={caps.canViewAsEditor} timezone={timezone} className="order-first xl:order-none xl:sticky xl:top-[calc(var(--topbar-height)+1.75rem)]" />}
      </div>
    </>
  );
}
