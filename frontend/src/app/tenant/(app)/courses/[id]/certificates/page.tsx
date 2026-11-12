import { notFound } from 'next/navigation';
import type { CourseAccess, CourseDto } from '@/lib/api/types';
import { hasCapability, requireSession, serverApiOrNull } from '@/lib/auth/server';
import { CourseBreadcrumbs } from '../course-breadcrumbs';
import { LazyCertificatesView } from './lazy';

export default async function CertificatesPage({ params }: { params: Promise<{ id: string }> }) {
  const { id } = await params;
  const { access, me } = await requireSession(`/courses/${id}/certificates`);
  const enc = encodeURIComponent(id);
  const [caps, course] = await Promise.all([
    serverApiOrNull<CourseAccess>(`/api/tenant/courses/${enc}/access`, access),
    serverApiOrNull<CourseDto>(`/api/tenant/courses/${enc}`, access),
  ]);
  // Ver la lista exige emitir; configurar, editar el curso. Quien no puede ninguna de las dos no tiene esta pantalla (no se le confirma que existe).
  if (!course || !(caps?.canIssueCertificates || caps?.canUpdate)) notFound();
  return (
    <div className="mx-auto w-full max-w-5xl px-5 py-8">
      <CourseBreadcrumbs courseId={id} course={course} trail={[{ msg: 'certificates.title' }]} />
      <LazyCertificatesView courseId={id} course={course} canIssue={caps.canIssueCertificates} canManage={hasCapability(me, 'certificate:manage')} />
    </div>
  );
}
