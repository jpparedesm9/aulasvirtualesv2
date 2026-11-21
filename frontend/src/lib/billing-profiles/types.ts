export type IdType = 'CEDULA' | 'RUC';
/** `INSTITUTION`: perfiles de la institución (planes y paquetes); `PERSONAL`: del usuario en esa institución (membresía). */
export type ProfileScope = 'INSTITUTION' | 'PERSONAL';

/** Los seis datos de facturación; el servidor los guarda cifrados juntos. Nunca nada de la tarjeta. */
export interface ProfileData { idType: IdType; identification: string; name: string; address: string; phone: string; email: string }

export interface BillingProfile { id: string; label: string | null; isDefault: boolean; data: ProfileData; updatedAt: string }

/** `canSave` es falso sin la clave maestra de la plataforma: el checkout funciona igual, sin la casilla de guardar. */
export interface ProfileListing { profiles: BillingProfile[]; canSave: boolean; max: number }

export interface CreateProfileBody extends ProfileData {
  scope: ProfileScope;
  label?: string | null;
  isDefault?: boolean;
  /** Obligatorio `true`: el servidor responde 422 `consent` sin él. */
  consent: true;
}

/** `isDefault: false` no desmarca el predeterminado: solo se mueve al marcar otro perfil o al borrar el predeterminado. */
export interface UpdateProfileBody extends ProfileData { label?: string | null; isDefault?: boolean }
