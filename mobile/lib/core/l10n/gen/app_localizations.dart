import 'dart:async';

import 'package:flutter/foundation.dart';
import 'package:flutter/widgets.dart';
import 'package:material_ui/material_ui.dart' show GlobalMaterialLocalizations;
import 'package:intl/intl.dart' as intl;

import 'app_localizations_en.dart';
import 'app_localizations_es.dart';

// ignore_for_file: type=lint

/// Callers can lookup localized strings with an instance of AppLocalizations
/// returned by `AppLocalizations.of(context)`.
///
/// Applications need to include `AppLocalizations.delegate()` in their app's
/// `localizationDelegates` list, and the locales they support in the app's
/// `supportedLocales` list. For example:
///
/// ```dart
/// import 'gen/app_localizations.dart';
///
/// return MaterialApp(
///   localizationsDelegates: AppLocalizations.localizationsDelegates,
///   supportedLocales: AppLocalizations.supportedLocales,
///   home: MyApplicationHome(),
/// );
/// ```
///
/// ## Update pubspec.yaml
///
/// Please make sure to update your pubspec.yaml to include the following
/// packages:
///
/// ```yaml
/// dependencies:
///   # Internationalization support.
///   flutter_localizations:
///     sdk: flutter
///   intl: any # Use the pinned version from flutter_localizations
///
///   # Rest of dependencies
/// ```
///
/// ## iOS Applications
///
/// iOS applications define key application metadata, including supported
/// locales, in an Info.plist file that is built into the application bundle.
/// To configure the locales supported by your app, you’ll need to edit this
/// file.
///
/// First, open your project’s ios/Runner.xcworkspace Xcode workspace file.
/// Then, in the Project Navigator, open the Info.plist file under the Runner
/// project’s Runner folder.
///
/// Next, select the Information Property List item, select Add Item from the
/// Editor menu, then select Localizations from the pop-up menu.
///
/// Select and expand the newly-created Localizations item then, for each
/// locale your application supports, add a new item and select the locale
/// you wish to add from the pop-up menu in the Value field. This list should
/// be consistent with the languages listed in the AppLocalizations.supportedLocales
/// property.
abstract class AppLocalizations {
  AppLocalizations(String locale)
    : localeName = intl.Intl.canonicalizedLocale(locale.toString());

  final String localeName;

  static AppLocalizations of(BuildContext context) {
    return Localizations.of<AppLocalizations>(context, AppLocalizations)!;
  }

  static const LocalizationsDelegate<AppLocalizations> delegate =
      _AppLocalizationsDelegate();

  /// A list of this localizations delegate along with the default localizations
  /// delegates.
  ///
  /// Returns a list of localizations delegates containing this delegate along with
  /// GlobalMaterialLocalizations.delegates.
  ///
  /// Additional delegates can be added by appending to this list in
  /// MaterialApp. This list does not have to be used at all if a custom list
  /// of delegates is preferred or required.
  static const List<LocalizationsDelegate<dynamic>> localizationsDelegates =
      <LocalizationsDelegate<dynamic>>[
        delegate,
        ...GlobalMaterialLocalizations.delegates,
      ];

  /// A list of this localizations delegate's supported locales.
  static const List<Locale> supportedLocales = <Locale>[
    Locale('es'),
    Locale('en'),
  ];

  /// No description provided for @appName.
  ///
  /// In es, this message translates to:
  /// **'AulasVirtuales'**
  String get appName;

  /// No description provided for @connectTitle.
  ///
  /// In es, this message translates to:
  /// **'Conectar'**
  String get connectTitle;

  /// No description provided for @addressLabel.
  ///
  /// In es, this message translates to:
  /// **'Dirección de tu institución'**
  String get addressLabel;

  /// No description provided for @addressHint.
  ///
  /// In es, this message translates to:
  /// **'micolegio.aulasvirtuales.cloud'**
  String get addressHint;

  /// No description provided for @continueButton.
  ///
  /// In es, this message translates to:
  /// **'Continuar'**
  String get continueButton;

  /// No description provided for @scanQr.
  ///
  /// In es, this message translates to:
  /// **'Escanear código QR'**
  String get scanQr;

  /// No description provided for @cameraDenied.
  ///
  /// In es, this message translates to:
  /// **'No tienes activado el permiso de la cámara. Actívalo en los ajustes de tu teléfono o escribe la dirección.'**
  String get cameraDenied;

  /// No description provided for @cameraUnavailable.
  ///
  /// In es, this message translates to:
  /// **'No pudimos abrir la cámara. Escribe la dirección.'**
  String get cameraUnavailable;

  /// No description provided for @back.
  ///
  /// In es, this message translates to:
  /// **'Volver'**
  String get back;

  /// No description provided for @retry.
  ///
  /// In es, this message translates to:
  /// **'Reintentar'**
  String get retry;

  /// No description provided for @needHelp.
  ///
  /// In es, this message translates to:
  /// **'¿Necesitas ayuda?'**
  String get needHelp;

  /// No description provided for @helpBody.
  ///
  /// In es, this message translates to:
  /// **'Es la dirección que usas en el navegador para entrar a tu aula virtual. Si no la sabes, pídela a tu institución.'**
  String get helpBody;

  /// No description provided for @userLabel.
  ///
  /// In es, this message translates to:
  /// **'Correo o usuario'**
  String get userLabel;

  /// No description provided for @passwordLabel.
  ///
  /// In es, this message translates to:
  /// **'Contraseña'**
  String get passwordLabel;

  /// No description provided for @signIn.
  ///
  /// In es, this message translates to:
  /// **'Ingresar'**
  String get signIn;

  /// No description provided for @forgotPassword.
  ///
  /// In es, this message translates to:
  /// **'¿Olvidaste tu contraseña?'**
  String get forgotPassword;

  /// No description provided for @change.
  ///
  /// In es, this message translates to:
  /// **'Cambiar'**
  String get change;

  /// No description provided for @signingIn.
  ///
  /// In es, this message translates to:
  /// **'Ingresando…'**
  String get signingIn;

  /// No description provided for @continueWithGoogle.
  ///
  /// In es, this message translates to:
  /// **'Continuar con Google'**
  String get continueWithGoogle;

  /// No description provided for @continueWithMicrosoft.
  ///
  /// In es, this message translates to:
  /// **'Continuar con Microsoft'**
  String get continueWithMicrosoft;

  /// No description provided for @institutionsTitle.
  ///
  /// In es, this message translates to:
  /// **'Tus instituciones'**
  String get institutionsTitle;

  /// No description provided for @addInstitution.
  ///
  /// In es, this message translates to:
  /// **'Agregar institución'**
  String get addInstitution;

  /// No description provided for @sessionExpired.
  ///
  /// In es, this message translates to:
  /// **'Sesión vencida'**
  String get sessionExpired;

  /// No description provided for @signedOut.
  ///
  /// In es, this message translates to:
  /// **'Sin sesión'**
  String get signedOut;

  /// No description provided for @institutionOptions.
  ///
  /// In es, this message translates to:
  /// **'Opciones de {name}'**
  String institutionOptions(String name);

  /// No description provided for @removeInstitution.
  ///
  /// In es, this message translates to:
  /// **'Quitar institución'**
  String get removeInstitution;

  /// No description provided for @removeConfirm.
  ///
  /// In es, this message translates to:
  /// **'¿Quitar {name} de este teléfono?'**
  String removeConfirm(String name);

  /// No description provided for @cancel.
  ///
  /// In es, this message translates to:
  /// **'Cancelar'**
  String get cancel;

  /// No description provided for @remove.
  ///
  /// In es, this message translates to:
  /// **'Quitar'**
  String get remove;

  /// No description provided for @homeTitle.
  ///
  /// In es, this message translates to:
  /// **'Inicio'**
  String get homeTitle;

  /// No description provided for @greeting.
  ///
  /// In es, this message translates to:
  /// **'Hola, {name}'**
  String greeting(String name);

  /// No description provided for @comingSoon.
  ///
  /// In es, this message translates to:
  /// **'Aquí irán tus cursos, el calendario y los avisos.'**
  String get comingSoon;

  /// No description provided for @switchInstitution.
  ///
  /// In es, this message translates to:
  /// **'Cambiar de institución'**
  String get switchInstitution;

  /// No description provided for @signOut.
  ///
  /// In es, this message translates to:
  /// **'Cerrar sesión'**
  String get signOut;

  /// No description provided for @settingsTitle.
  ///
  /// In es, this message translates to:
  /// **'Configuración'**
  String get settingsTitle;

  /// No description provided for @language.
  ///
  /// In es, this message translates to:
  /// **'Idioma'**
  String get language;

  /// No description provided for @appearance.
  ///
  /// In es, this message translates to:
  /// **'Apariencia'**
  String get appearance;

  /// No description provided for @about.
  ///
  /// In es, this message translates to:
  /// **'Acerca de'**
  String get about;

  /// No description provided for @system.
  ///
  /// In es, this message translates to:
  /// **'Sistema'**
  String get system;

  /// No description provided for @light.
  ///
  /// In es, this message translates to:
  /// **'Claro'**
  String get light;

  /// No description provided for @dark.
  ///
  /// In es, this message translates to:
  /// **'Oscuro'**
  String get dark;

  /// No description provided for @languageSpanish.
  ///
  /// In es, this message translates to:
  /// **'Español'**
  String get languageSpanish;

  /// No description provided for @languageEnglish.
  ///
  /// In es, this message translates to:
  /// **'English'**
  String get languageEnglish;

  /// No description provided for @version.
  ///
  /// In es, this message translates to:
  /// **'Versión {version}'**
  String version(String version);

  /// No description provided for @errorAddressInvalid.
  ///
  /// In es, this message translates to:
  /// **'Escribe la dirección de tu institución, por ejemplo micolegio.aulasvirtuales.cloud'**
  String get errorAddressInvalid;

  /// No description provided for @errorInstitutionNotFound.
  ///
  /// In es, this message translates to:
  /// **'No encontramos esa institución. Revisa la dirección.'**
  String get errorInstitutionNotFound;

  /// No description provided for @errorOffline.
  ///
  /// In es, this message translates to:
  /// **'Sin conexión. Revisa tu internet e inténtalo de nuevo.'**
  String get errorOffline;

  /// No description provided for @errorServiceUnavailable.
  ///
  /// In es, this message translates to:
  /// **'El servicio no está disponible. Inténtalo de nuevo en unos minutos.'**
  String get errorServiceUnavailable;

  /// No description provided for @errorMaintenance.
  ///
  /// In es, this message translates to:
  /// **'La institución está en mantenimiento.'**
  String get errorMaintenance;

  /// No description provided for @errorRateLimited.
  ///
  /// In es, this message translates to:
  /// **'Demasiados intentos. Espera {seconds} segundos.'**
  String errorRateLimited(int seconds);

  /// No description provided for @errorInvalidCredentials.
  ///
  /// In es, this message translates to:
  /// **'Usuario o contraseña incorrectos.'**
  String get errorInvalidCredentials;

  /// No description provided for @errorAccountLocked.
  ///
  /// In es, this message translates to:
  /// **'Cuenta bloqueada por varios intentos fallidos. Inténtalo más tarde.'**
  String get errorAccountLocked;

  /// No description provided for @errorAccountSuspended.
  ///
  /// In es, this message translates to:
  /// **'Tu cuenta está suspendida. Habla con tu institución.'**
  String get errorAccountSuspended;

  /// No description provided for @errorUnknown.
  ///
  /// In es, this message translates to:
  /// **'Algo salió mal. Inténtalo de nuevo.'**
  String get errorUnknown;

  /// No description provided for @ssoNotRegistered.
  ///
  /// In es, this message translates to:
  /// **'No tienes una cuenta en esta institución.'**
  String get ssoNotRegistered;

  /// No description provided for @ssoPending.
  ///
  /// In es, this message translates to:
  /// **'Tu cuenta todavía no está activa.'**
  String get ssoPending;

  /// No description provided for @ssoNoSeats.
  ///
  /// In es, this message translates to:
  /// **'La institución no tiene cupos disponibles.'**
  String get ssoNoSeats;

  /// No description provided for @ssoLinkedElsewhere.
  ///
  /// In es, this message translates to:
  /// **'Esa cuenta ya está vinculada a otro usuario.'**
  String get ssoLinkedElsewhere;

  /// No description provided for @ssoDomainNotAllowed.
  ///
  /// In es, this message translates to:
  /// **'Tu correo no pertenece a un dominio permitido por la institución.'**
  String get ssoDomainNotAllowed;

  /// No description provided for @ssoNotEnabled.
  ///
  /// In es, this message translates to:
  /// **'Este ingreso no está disponible en tu institución.'**
  String get ssoNotEnabled;

  /// No description provided for @ssoFailed.
  ///
  /// In es, this message translates to:
  /// **'No se pudo ingresar. Inténtalo de nuevo.'**
  String get ssoFailed;
}

class _AppLocalizationsDelegate
    extends LocalizationsDelegate<AppLocalizations> {
  const _AppLocalizationsDelegate();

  @override
  Future<AppLocalizations> load(Locale locale) {
    return SynchronousFuture<AppLocalizations>(lookupAppLocalizations(locale));
  }

  @override
  bool isSupported(Locale locale) =>
      <String>['en', 'es'].contains(locale.languageCode);

  @override
  bool shouldReload(_AppLocalizationsDelegate old) => false;
}

AppLocalizations lookupAppLocalizations(Locale locale) {
  // Lookup logic when only language code is specified.
  switch (locale.languageCode) {
    case 'en':
      return AppLocalizationsEn();
    case 'es':
      return AppLocalizationsEs();
  }

  throw FlutterError(
    'AppLocalizations.delegate failed to load unsupported locale "$locale". This is likely '
    'an issue with the localizations generation tool. Please file an issue '
    'on GitHub with a reproducible sample app and the gen-l10n configuration '
    'that was used.',
  );
}
