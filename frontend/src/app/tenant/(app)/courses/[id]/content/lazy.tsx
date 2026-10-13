'use client';
import dynamic from 'next/dynamic';
import { DialogLoading } from '@/components/ui/dialog-loading';
import { Skeleton } from '@/components/ui/skeleton';

/** Los diálogos de «Agregar» se cargan al abrirlos por primera vez (presupuesto de bundle por ruta). */
export const LazyAddFileDialog = dynamic(() => import('./add-file-dialog').then((m) => m.AddFileDialog), { loading: () => <DialogLoading /> });
export const LazyAddLinkDialog = dynamic(() => import('./add-link-dialog').then((m) => m.AddLinkDialog), { loading: () => <DialogLoading /> });
export const LazyAddForumDialog = dynamic(() => import('./add-forum-dialog').then((m) => m.AddForumDialog), { loading: () => <DialogLoading /> });

const loading = () => <div className="grid gap-5" aria-hidden><Skeleton className="h-16" /><Skeleton className="h-16" /></div>;

/** Editor y portada en chunks propios: la ficha del curso no los descarga hasta abrir la pestaña (presupuesto de bundle). */
export const LazyContentEditor = dynamic(() => import('./content-editor').then((m) => m.ContentEditor), { loading });
export const LazyCourseHome = dynamic(() => import('./course-home').then((m) => m.CourseHome), { loading });

/** El panel de la tarea (formulario, subidas, estados) se descarga solo al abrir un ítem ASSIGNMENT. */
export const LazyAssignmentPanel = dynamic(() => import('./assignment-panel').then((m) => m.AssignmentPanel), { loading });
