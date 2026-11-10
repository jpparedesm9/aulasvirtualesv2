/** Raíz de las claves de cobros de la institución. */
export const billingKey = ['billing'] as const;
export const billingOverviewKey = [...billingKey, 'overview'] as const;
/** Previsualización del cambio a un plan y periodo (crédito y fecha del primer cobro). */
export const billingPreviewKey = (planCode: string, period: string) => [...billingKey, 'preview', planCode, period] as const;
