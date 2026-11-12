'use client';
import { useTranslations } from 'next-intl';
import { PageHeader } from '@/components/app/page-header';
import { ReadOnlyNotice } from '@/components/app/read-only-notice';
import { Alert, Button, Skeleton } from '@/components/ui';
import { useApiQuery } from '@/lib/api/hooks';
import type { CourseDto } from '@/lib/api/types';
import { useCertificateSettings } from '@/lib/certificates/hooks';
import { ParticipantsTable } from './participants-table';
import { SettingsForm } from './settings-form';

/**
 * Certificados del curso: arriba la configuración (editable con `canConfigure` y el curso escribible) y debajo la lista de estudiantes con el
 * visto bueno, lo emitido y las acciones de emitir, regenerar y revocar. La lista exige `canIssue` (`certificate:issue`); quien solo puede editar el curso
 * ve únicamente la configuración. `canManage` (`certificate:manage`, de la institución) habilita «Revocar».
 */
export function CertificatesView({ courseId, course: initial, canIssue, canManage }: { courseId: string; course: CourseDto; canIssue: boolean; canManage: boolean }) {
  const t = useTranslations('certificates');
  const tc = useTranslations('common');
  const { data: course = initial } = useApiQuery<CourseDto>(['course', courseId], `tenant/courses/${courseId}`, { initialData: initial });
  const { data: settings, isPending, isError, refetch } = useCertificateSettings(courseId);

  return (
    <div className="grid gap-9">
      <PageHeader title={t('title')} description={course.fullName} />
      {course.readOnly ? <ReadOnlyNotice /> : null}

      <section aria-labelledby="cert-settings-title" className="grid gap-5">
        <h2 id="cert-settings-title" className="text-lg font-semibold tracking-tight text-fg-primary">{t('settings.title')}</h2>
        {isPending ? <Skeleton className="h-40" /> : isError ? (
          <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => refetch()}>{tc('retry')}</Button>}>{t('settings.loadError')}</Alert>
        ) : (
          // Sin `key` por los datos: una recarga en segundo plano no debe borrar lo que se está editando ni el aviso de «guardado».
          <SettingsForm courseId={courseId} settings={settings} editable={settings.canConfigure && !course.readOnly} />
        )}
      </section>

      {canIssue ? (
        <section aria-labelledby="cert-list-title" className="grid gap-5">
          <h2 id="cert-list-title" className="text-lg font-semibold tracking-tight text-fg-primary">{t('list.title')}</h2>
          <ParticipantsTable courseId={courseId} courseName={course.shortName} canManage={canManage} />
        </section>
      ) : null}
    </div>
  );
}
