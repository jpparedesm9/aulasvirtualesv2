'use client';
import type { FeaturedCoursesBlock } from '@/lib/site/types';
import { CoursePicker } from './course-picker';
import type { FormProps } from './form-types';

export function FeaturedCoursesForm({ block, change }: FormProps<FeaturedCoursesBlock>) {
  return <CoursePicker value={block.props.courseIds} keepOne onChange={(courseIds) => change({ courseIds })} />;
}
