/** Con el ahorro de datos los sondeos en segundo plano se espacian este número de veces. */
export const DATA_SAVER_POLL_FACTOR = 5;

export const pollInterval = (ms: number, active: boolean): number => (active ? ms * DATA_SAVER_POLL_FACTOR : ms);
