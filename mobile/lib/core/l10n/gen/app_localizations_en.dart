// ignore: unused_import
import 'package:intl/intl.dart' as intl;

import 'app_localizations.dart';

// ignore_for_file: type=lint

/// The translations for English (`en`).
class AppLocalizationsEn extends AppLocalizations {
  AppLocalizationsEn([String locale = 'en']) : super(locale);

  @override
  String get appName => 'AulasVirtuales';

  @override
  String get connectTitle => 'Connect';

  @override
  String get addressLabel => 'Your institution\'s address';

  @override
  String get addressHint => 'myschool.aulasvirtuales.cloud';

  @override
  String get continueButton => 'Continue';

  @override
  String get scanQr => 'Scan QR code';

  @override
  String get cameraDenied =>
      'Camera access is turned off. Turn it on in your phone\'s settings, or type the address.';

  @override
  String get cameraUnavailable =>
      'We couldn\'t open the camera. Type the address instead.';

  @override
  String get back => 'Back';

  @override
  String get retry => 'Try again';

  @override
  String get needHelp => 'Need help?';

  @override
  String get helpBody =>
      'It\'s the address you use in the browser to get into your virtual classroom. If you don\'t know it, ask your institution.';

  @override
  String get userLabel => 'Email or username';

  @override
  String get passwordLabel => 'Password';

  @override
  String get signIn => 'Sign in';

  @override
  String get forgotPassword => 'Forgot your password?';

  @override
  String get change => 'Change';

  @override
  String get signingIn => 'Signing in…';

  @override
  String get continueWithGoogle => 'Continue with Google';

  @override
  String get continueWithMicrosoft => 'Continue with Microsoft';

  @override
  String get institutionsTitle => 'Your institutions';

  @override
  String get addInstitution => 'Add institution';

  @override
  String get sessionExpired => 'Session expired';

  @override
  String get signedOut => 'Signed out';

  @override
  String institutionOptions(String name) {
    return 'Options for $name';
  }

  @override
  String get removeInstitution => 'Remove institution';

  @override
  String removeConfirm(String name) {
    return 'Remove $name from this phone?';
  }

  @override
  String get cancel => 'Cancel';

  @override
  String get remove => 'Remove';

  @override
  String get homeTitle => 'Home';

  @override
  String greeting(String name) {
    return 'Hi, $name';
  }

  @override
  String get comingSoon =>
      'Your courses, calendar and announcements will show up here.';

  @override
  String get switchInstitution => 'Switch institution';

  @override
  String get signOut => 'Sign out';

  @override
  String get settingsTitle => 'Settings';

  @override
  String get language => 'Language';

  @override
  String get appearance => 'Appearance';

  @override
  String get about => 'About';

  @override
  String get system => 'System';

  @override
  String get light => 'Light';

  @override
  String get dark => 'Dark';

  @override
  String get languageSpanish => 'Español';

  @override
  String get languageEnglish => 'English';

  @override
  String version(String version) {
    return 'Version $version';
  }

  @override
  String get errorAddressInvalid =>
      'Type your institution\'s address, for example myschool.aulasvirtuales.cloud';

  @override
  String get errorInstitutionNotFound =>
      'We couldn\'t find that institution. Check the address.';

  @override
  String get errorOffline =>
      'No connection. Check your internet and try again.';

  @override
  String get errorServiceUnavailable =>
      'The service is unavailable. Try again in a few minutes.';

  @override
  String get errorMaintenance => 'The institution is under maintenance.';

  @override
  String errorRateLimited(int seconds) {
    return 'Too many attempts. Wait $seconds seconds.';
  }

  @override
  String get errorInvalidCredentials => 'Wrong username or password.';

  @override
  String get errorAccountLocked =>
      'Account locked after several failed attempts. Try again later.';

  @override
  String get errorAccountSuspended =>
      'Your account is suspended. Contact your institution.';

  @override
  String get errorUnknown => 'Something went wrong. Try again.';

  @override
  String get ssoNotRegistered =>
      'You don\'t have an account at this institution.';

  @override
  String get ssoPending => 'Your account isn\'t active yet.';

  @override
  String get ssoNoSeats => 'The institution has no seats available.';

  @override
  String get ssoLinkedElsewhere =>
      'That account is already linked to another user.';

  @override
  String get ssoDomainNotAllowed =>
      'Your email doesn\'t belong to a domain allowed by the institution.';

  @override
  String get ssoNotEnabled =>
      'This sign-in option isn\'t available at your institution.';

  @override
  String get ssoFailed => 'Couldn\'t sign you in. Try again.';
}
