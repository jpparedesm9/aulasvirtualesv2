import type { UnifiedPaymentsParams, WithdrawalQueueParams } from './api';

export const platformWithdrawalsKey = ['platform', 'withdrawals'] as const;
/** Sin parámetros devuelve la raíz de todas las colas (para invalidarlas juntas). */
export const withdrawalQueueKey = (params?: WithdrawalQueueParams) => (params ? [...platformWithdrawalsKey, 'queue', params] as const : [...platformWithdrawalsKey, 'queue'] as const);
export const withdrawalCountsKey = [...platformWithdrawalsKey, 'counts'] as const;
export const withdrawalDetailKey = (id: string) => [...platformWithdrawalsKey, 'detail', id] as const;
/** Fuera de `['platform','billing','payments']`: `useMarkRefunded` de A reescribe esas cachés como arreglos de `PaymentRow` (R13). */
export const unifiedPaymentsKey = (params?: UnifiedPaymentsParams) => (params ? ['platform', 'payments', params] as const : ['platform', 'payments'] as const);
/** Raíz de todas las cachés del libro mayor (se invalida junta tras una transición). */
export const ledgerRootKey = ['platform', 'ledger'] as const;
export const ledgerKey = (tenantId: string, page = 0) => ['platform', 'ledger', tenantId, page] as const;

/** Asientos por página del libro mayor (tope del backend). */
export const LEDGER_PAGE_SIZE = 100;
