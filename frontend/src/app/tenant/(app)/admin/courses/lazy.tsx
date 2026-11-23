'use client';
import dynamic from 'next/dynamic';
import { DialogLoading } from '@/components/ui/dialog-loading';

/** The edit panel loads the first time a row asks for it (route bundle budget). */
export const LazyEditCourseSheet = dynamic(() => import('./edit-course-sheet').then((m) => m.EditCourseSheet), { loading: () => <DialogLoading /> });
