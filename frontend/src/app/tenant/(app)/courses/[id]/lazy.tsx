'use client';
import dynamic from 'next/dynamic';

/** Los diálogos con formularios se cargan al abrirlos por primera vez (presupuesto de bundle por ruta). */
export const LazyEnrolDialog = dynamic(() => import('./enrol-dialog').then((m) => m.EnrolDialog), { loading: () => null });
export const LazyImportDialog = dynamic(() => import('./import-dialog').then((m) => m.ImportDialog), { loading: () => null });
export const LazyEditEnrollmentDialog = dynamic(() => import('./edit-enrollment-dialog').then((m) => m.EditEnrollmentDialog), { loading: () => null });
export const LazyMethodDialog = dynamic(() => import('./method-dialog').then((m) => m.MethodDialog), { loading: () => null });
