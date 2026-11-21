import type { ProfileScope } from './types';

/** Raíz de las claves de los perfiles de facturación. */
export const billingProfilesKey = ['billing-profiles'] as const;
export const billingProfilesScopeKey = (scope: ProfileScope) => [...billingProfilesKey, scope] as const;
