/// File: web_auth.dart
///
/// The browser sheet of the system, where the person signs in with Google or
/// Microsoft. It is never a web view inside the app, so the app cannot see what
/// is typed there. Behind a provider so tests can replace it.
library;

import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_web_auth_2/flutter_web_auth_2.dart';

import '../../../core/config/app_config.dart';
import '../../../core/errors/failure.dart';

/// Class: WebAuth
///
/// Opens a sign-in page and waits for it to return to the app.
abstract interface class WebAuth {
  /// Function: authenticate
  ///
  /// Parameters:
  ///
  ///    url - The sign-in page.
  ///
  /// Returns:
  ///
  ///    The address the page returned to, or null when the person closed the
  ///    sheet.
  ///
  /// Throws:
  ///
  ///    `Failure` of kind `sso` when the sheet could not do its work.
  Future<Uri?> authenticate(Uri url);
}

/// Class: SystemWebAuth
///
/// The `WebAuth` of the phone: `ASWebAuthenticationSession` on iOS, a browser
/// tab on Android. It returns through `AppConfig.callbackScheme`.
class SystemWebAuth implements WebAuth {
  @override
  Future<Uri?> authenticate(Uri url) async {
    try {
      final result = await FlutterWebAuth2.authenticate(
        url: url.toString(),
        callbackUrlScheme: AppConfig.callbackScheme,
      );
      return Uri.parse(result);
    } on PlatformException catch (e) {
      if (e.code == 'CANCELED') return null;
      throw _failed;
    } on MissingPluginException {
      throw _failed;
    } on FormatException {
      // What came back is not an address.
      throw _failed;
    }
  }

  static const _failed = Failure(FailureKind.sso, code: 'failed');
}

/// Variable: webAuthProvider
///
/// The `WebAuth` the app uses.
final webAuthProvider = Provider<WebAuth>((_) => SystemWebAuth());
