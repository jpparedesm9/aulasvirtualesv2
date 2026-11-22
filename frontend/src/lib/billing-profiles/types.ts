/**
 * File: billing-profiles/types.ts
 *
 * Types of the saved billing profiles. The server stores them encrypted together and never stores card data.
 */
export type IdType = 'CEDULA' | 'RUC';
/**
 * Type: ProfileScope
 *
 * `INSTITUTION`: institution profiles (plans and packages); `PERSONAL`: the user's profiles in that institution (membership).
 */
export type ProfileScope = 'INSTITUTION' | 'PERSONAL';

/**
 * Interface: ProfileData
 *
 * The six billing data fields; the server stores them encrypted together. Never anything from the card.
 */
export interface ProfileData { idType: IdType; identification: string; name: string; address: string; phone: string; email: string }

/**
 * Interface: BillingProfile
 *
 * `readable: false`: the server can no longer decrypt it (another master key): without `data`, it can only be deleted (or rewritten). It counts toward
 * the cap like the others.
 */
export interface BillingProfile { id: string; label: string | null; isDefault: boolean; readable: boolean; data: ProfileData | null; updatedAt: string }

/**
 * Type: ReadableProfile
 *
 * A profile with its data: the only kind the checkout can choose or edit.
 */
export type ReadableProfile = BillingProfile & { readable: true; data: ProfileData };
export const isReadable = (p: BillingProfile): p is ReadableProfile => p.readable && p.data !== null;

/**
 * Interface: ProfileListing
 *
 * `canSave` is false without the platform master key: the checkout works the same, without the save checkbox.
 */
export interface ProfileListing { profiles: BillingProfile[]; canSave: boolean; max: number }

export interface CreateProfileBody extends ProfileData {
  scope: ProfileScope;
  label?: string | null;
  isDefault?: boolean;
  /** Required `true`: the server answers 422 `consent` without it. */
  consent: true;
}

/**
 * Interface: UpdateProfileBody
 *
 * `isDefault: false` does not unmark the default: it only moves when another profile is marked or the default one is deleted.
 */
export interface UpdateProfileBody extends ProfileData { label?: string | null; isDefault?: boolean }
