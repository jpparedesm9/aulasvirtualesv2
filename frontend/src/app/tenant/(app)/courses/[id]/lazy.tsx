'use client';
import dynamic from 'next/dynamic';
import { DialogLoading } from '@/components/ui/dialog-loading';

/** Los diálogos con formularios se cargan al abrirlos por primera vez (presupuesto de bundle por ruta). */
export const LazyEnrolDialog = dynamic(() => import('./enrol-dialog').then((m) => m.EnrolDialog), { loading: () => <DialogLoading /> });
export const LazyImportDialog = dynamic(() => import('./import-dialog').then((m) => m.ImportDialog), { loading: () => <DialogLoading /> });
export const LazyEditEnrollmentDialog = dynamic(() => import('./edit-enrollment-dialog').then((m) => m.EditEnrollmentDialog), { loading: () => <DialogLoading /> });
export const LazyMethodDialog = dynamic(() => import('./method-dialog').then((m) => m.MethodDialog), { loading: () => <DialogLoading /> });
