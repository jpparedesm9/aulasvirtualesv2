/**
 * File: billing-profiles/types.ts
 *
 * Tipos de los perfiles de facturación guardados. El servidor los guarda cifrados juntos y nunca guarda datos de la tarjeta.
 */
export type IdType = 'CEDULA' | 'RUC';
/**
 * Type: ProfileScope
 *
 * `INSTITUTION`: perfiles de la institución (planes y paquetes); `PERSONAL`: del usuario en esa institución (membresía).
 */
export type ProfileScope = 'INSTITUTION' | 'PERSONAL';

/**
 * Interface: ProfileData
 *
 * Los seis datos de facturación; el servidor los guarda cifrados juntos. Nunca nada de la tarjeta.
 */
export interface ProfileData { idType: IdType; identification: string; name: string; address: string; phone: string; email: string }

/**
 * Interface: BillingProfile
 *
 * `readable: false`: el servidor ya no puede descifrarlo (otra clave maestra): sin `data`, solo se puede borrar (o reescribir). Cuenta para
 * el tope igual que los demás.
 */
export interface BillingProfile { id: string; label: string | null; isDefault: boolean; readable: boolean; data: ProfileData | null; updatedAt: string }

/**
 * Type: ReadableProfile
 *
 * Un perfil con sus datos: el único que el checkout puede elegir o editar.
 */
export type ReadableProfile = BillingProfile & { readable: true; data: ProfileData };
export const isReadable = (p: BillingProfile): p is ReadableProfile => p.readable && p.data !== null;

/**
 * Interface: ProfileListing
 *
 * `canSave` es falso sin la clave maestra de la plataforma: el checkout funciona igual, sin la casilla de guardar.
 */
export interface ProfileListing { profiles: BillingProfile[]; canSave: boolean; max: number }

export interface CreateProfileBody extends ProfileData {
  scope: ProfileScope;
  label?: string | null;
  isDefault?: boolean;
  /** Obligatorio `true`: el servidor responde 422 `consent` sin él. */
  consent: true;
}

/**
 * Interface: UpdateProfileBody
 *
 * `isDefault: false` no desmarca el predeterminado: solo se mueve al marcar otro perfil o al borrar el predeterminado.
 */
export interface UpdateProfileBody extends ProfileData { label?: string | null; isDefault?: boolean }
