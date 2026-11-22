package cloud.aulasvirtuales.lms.identity;

/**
 * Interface: PreparedPassword
 *
 * Una contraseña que ya pasó la política de la institución y cuyo hash ya está calculado. Solo la crea
 * {@link UserAccounts#preparePassword} y solo {@link UserAccounts} sabe leerla: quien la lleva de un sitio a otro no ve nada de ella.
 *
 * Existe para separar el cálculo del hash (Argon2, caro a propósito) de la transacción que lo guarda: se prepara sin transacción
 * abierta y se entrega después, ya dentro, a {@link UserAccounts#create(NewUser, PreparedPassword)},
 * {@link UserAccounts#createPending(NewUser, PreparedPassword)} o {@link UserAccounts#changePassword}.
 */
public interface PreparedPassword { }
