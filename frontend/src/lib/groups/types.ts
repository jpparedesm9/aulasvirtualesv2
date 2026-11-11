import type { GroupMode, GroupRef, UserRef } from '@/lib/api/types';

export type { GroupMode, GroupRef };

export interface GroupDto { id: string; name: string; idNumber: string | null; description: string; students: number; teachers: number }
/** `ENROL`: el paralelo lo puso un método de matrícula; no se quita a mano. */
export interface GroupMemberDto { user: UserRef; teaching: boolean; source: 'MANUAL' | 'ENROL' }
export type MemberOutcome = 'ADDED' | 'MOVED' | 'ALREADY' | 'NOT_ENROLLED' | 'PROTECTED';
export interface MemberResult { userId: string; outcome: MemberOutcome }
/** `canManage` ya descuenta la restricción del docente; la interfaz usa este y no `CourseAccess.canManageGroups`. */
export interface GroupAccess { canManage: boolean; restricted: boolean }
export interface CreateGroupInput { name: string; idNumber: string | null; description: string }
export interface UpdateGroupInput { name?: string; idNumber?: string | null; description?: string }
