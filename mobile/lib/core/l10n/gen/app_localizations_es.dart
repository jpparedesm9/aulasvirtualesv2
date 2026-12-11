// ignore: unused_import
import 'package:intl/intl.dart' as intl;

import 'app_localizations.dart';

// ignore_for_file: type=lint

/// The translations for Spanish Castilian (`es`).
class AppLocalizationsEs extends AppLocalizations {
  AppLocalizationsEs([String locale = 'es']) : super(locale);

  @override
  String get appName => 'AulasVirtuales';

  @override
  String get connectTitle => 'Conectar';

  @override
  String get addressLabel => 'Dirección de tu institución';

  @override
  String get addressHint => 'micolegio.aulasvirtuales.cloud';

  @override
  String get continueButton => 'Continuar';

  @override
  String get scanQr => 'Escanear código QR';

  @override
  String get cameraDenied =>
      'No tienes activado el permiso de la cámara. Actívalo en los ajustes de tu teléfono o escribe la dirección.';

  @override
  String get cameraUnavailable =>
      'No pudimos abrir la cámara. Escribe la dirección.';

  @override
  String get back => 'Volver';

  @override
  String get retry => 'Reintentar';

  @override
  String get needHelp => '¿Necesitas ayuda?';

  @override
  String get helpBody =>
      'Es la dirección que usas en el navegador para entrar a tu aula virtual. Si no la sabes, pídela a tu institución.';

  @override
  String get userLabel => 'Correo o usuario';

  @override
  String get passwordLabel => 'Contraseña';

  @override
  String get signIn => 'Ingresar';

  @override
  String get forgotPassword => '¿Olvidaste tu contraseña?';

  @override
  String get change => 'Cambiar';

  @override
  String get signingIn => 'Ingresando…';

  @override
  String get continueWithGoogle => 'Continuar con Google';

  @override
  String get continueWithMicrosoft => 'Continuar con Microsoft';

  @override
  String get institutionsTitle => 'Tus instituciones';

  @override
  String get addInstitution => 'Agregar institución';

  @override
  String get sessionExpired => 'Sesión vencida';

  @override
  String get signedOut => 'Sin sesión';

  @override
  String institutionOptions(String name) {
    return 'Opciones de $name';
  }

  @override
  String get removeInstitution => 'Quitar institución';

  @override
  String removeConfirm(String name) {
    return '¿Quitar $name de este teléfono?';
  }

  @override
  String get cancel => 'Cancelar';

  @override
  String get remove => 'Quitar';

  @override
  String get homeTitle => 'Inicio';

  @override
  String greeting(String name) {
    return 'Hola, $name';
  }

  @override
  String get comingSoon => 'Aquí irán tus cursos, el calendario y los avisos.';

  @override
  String get switchInstitution => 'Cambiar de institución';

  @override
  String get signOut => 'Cerrar sesión';

  @override
  String get settingsTitle => 'Configuración';

  @override
  String get language => 'Idioma';

  @override
  String get appearance => 'Apariencia';

  @override
  String get about => 'Acerca de';

  @override
  String get system => 'Sistema';

  @override
  String get light => 'Claro';

  @override
  String get dark => 'Oscuro';

  @override
  String get languageSpanish => 'Español';

  @override
  String get languageEnglish => 'English';

  @override
  String version(String version) {
    return 'Versión $version';
  }

  @override
  String get errorAddressInvalid =>
      'Escribe la dirección de tu institución, por ejemplo micolegio.aulasvirtuales.cloud';

  @override
  String get errorInstitutionNotFound =>
      'No encontramos esa institución. Revisa la dirección.';

  @override
  String get errorOffline =>
      'Sin conexión. Revisa tu internet e inténtalo de nuevo.';

  @override
  String get errorServiceUnavailable =>
      'El servicio no está disponible. Inténtalo de nuevo en unos minutos.';

  @override
  String get errorMaintenance => 'La institución está en mantenimiento.';

  @override
  String errorRateLimited(int seconds) {
    return 'Demasiados intentos. Espera $seconds segundos.';
  }

  @override
  String get errorInvalidCredentials => 'Usuario o contraseña incorrectos.';

  @override
  String get errorAccountLocked =>
      'Cuenta bloqueada por varios intentos fallidos. Inténtalo más tarde.';

  @override
  String get errorAccountSuspended =>
      'Tu cuenta está suspendida. Habla con tu institución.';

  @override
  String get errorUnknown => 'Algo salió mal. Inténtalo de nuevo.';

  @override
  String get ssoNotRegistered => 'No tienes una cuenta en esta institución.';

  @override
  String get ssoPending => 'Tu cuenta todavía no está activa.';

  @override
  String get ssoNoSeats => 'La institución no tiene cupos disponibles.';

  @override
  String get ssoLinkedElsewhere =>
      'Esa cuenta ya está vinculada a otro usuario.';

  @override
  String get ssoDomainNotAllowed =>
      'Tu correo no pertenece a un dominio permitido por la institución.';

  @override
  String get ssoNotEnabled =>
      'Este ingreso no está disponible en tu institución.';

  @override
  String get ssoFailed => 'No se pudo ingresar. Inténtalo de nuevo.';
}
