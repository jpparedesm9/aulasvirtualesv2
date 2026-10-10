'use client';
import dynamic from 'next/dynamic';
import { DialogLoading } from '@/components/ui/dialog-loading';

/** Los diálogos con formularios se cargan al abrirlos por primera vez (presupuesto de bundle por ruta). */
export const LazyCreateCourseDialog = dynamic(() => import('./create-course-dialog').then((m) => m.CreateCourseDialog), { loading: () => <DialogLoading /> });
