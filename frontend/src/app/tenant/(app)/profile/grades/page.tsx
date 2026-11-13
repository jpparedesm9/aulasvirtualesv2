import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import { requireSession } from '@/lib/auth/server';
import { MyCoursesGrades } from './my-courses-grades';

/** «Mis notas»: la nota oficial de la persona en cada curso en el que es estudiante, con enlace a las notas de cada uno. */
export default async function MyGradesPage() {
  const t = await getTranslations('gradebook.myCourses');
  await requireSession('/profile/grades');
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <MyCoursesGrades />
    </>
  );
}
