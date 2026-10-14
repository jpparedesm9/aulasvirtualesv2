import type { PaymentsParams, SubscriptionsParams } from './api';

/** Raíz de las claves del portal de cobros. */
export const platformBillingKey = ['platform', 'billing'] as const;
export const plansKey = [...platformBillingKey, 'plans'] as const;
export const settingsKey = [...platformBillingKey, 'settings'] as const;
/** Sin parámetros devuelve la raíz de todas las listas (para invalidarlas juntas). */
export const subscriptionsKey = (params?: SubscriptionsParams) => (params ? [...platformBillingKey, 'subscriptions', params] as const : [...platformBillingKey, 'subscriptions'] as const);
/** Sin id devuelve la raíz de todos los detalles de institución. */
export const tenantKey = (id?: string) => (id ? [...platformBillingKey, 'tenant', id] as const : [...platformBillingKey, 'tenant'] as const);
export const paymentsKey = (params?: PaymentsParams) => (params ? [...platformBillingKey, 'payments', params] as const : [...platformBillingKey, 'payments'] as const);
export const couponsKey = [...platformBillingKey, 'coupons'] as const;
