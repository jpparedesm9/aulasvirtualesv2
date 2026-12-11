/// File: sso_sign_in.dart
///
/// Signing in to one institution with Google or Microsoft.
///
/// The server gives a *binding* when the flow starts and asks for it again to
/// exchange the pass the browser brought back. Another app that claimed the
/// callback scheme would get the pass but not the binding, which only ever lives
/// in the memory of this app. Neither is stored or logged.
library;

import '../../../core/config/app_config.dart';
import '../../../core/errors/failure.dart';
import '../../../core/network/api_client.dart';
import '../../../core/session/session_manager.dart';
import '../domain/sso_callback.dart';
import 'web_auth.dart';

/// The failure of a sign-in that did not work, with no reason to give.
const _failed = Failure(FailureKind.sso, code: 'failed');

/// Class: SsoOutcome
///
/// How a sign-in ended, when it did not fail.
sealed class SsoOutcome {
  const SsoOutcome();
}

/// Class: SsoSignedIn
///
/// The person signed in.
class SsoSignedIn extends SsoOutcome {
  const SsoSignedIn(this.tokens);

  /// Variable: tokens
  ///
  /// The tokens of the new session, for `SessionManager.completeSignIn`.
  final Tokens tokens;
}

/// Class: SsoCancelled
///
/// The person gave up; there is nothing to tell them.
class SsoCancelled extends SsoOutcome {
  const SsoCancelled();
}

/// Class: SsoSignIn
///
/// One sign-in through a provider, from start to tokens.
class SsoSignIn {
  /// Function: SsoSignIn
  ///
  /// Parameters:
  ///
  ///    client - The institution to sign in to.
  ///    web - Where the person signs in with the provider.
  SsoSignIn(this._client, this._web);

  final ApiClient _client;
  final WebAuth _web;

  /// Function: run
  ///
  /// Asks the institution for the page of the provider, opens it, and exchanges
  /// the pass it returns with.
  ///
  /// Parameters:
  ///
  ///    provider - `google` or `microsoft`.
  ///
  /// Returns:
  ///
  ///    `SsoSignedIn`, or `SsoCancelled` when the person closed the sheet or
  ///    declined at the provider.
  ///
  /// Throws:
  ///
  ///    `Failure`. Kind `sso` when the sign-in was refused, with the reason as
  ///    its code; any other kind when the institution could not be asked.
  Future<SsoOutcome> run(String provider) async {
    final start = await _client.post(
      'auth/sso/start',
      body: {'provider': provider, 'client': 'app'},
    );
    final (page, binding) = _readStart(start.json);

    final returned = await _web.authenticate(page);
    if (returned == null) return const SsoCancelled();
    final (:pass, :error) = parseSsoCallback(returned);
    if (error == 'cancelled') return const SsoCancelled();
    if (error != null) throw Failure(FailureKind.sso, code: error);
    if (pass == null) throw _failed;

    try {
      final response = await _client.post(
        'auth/sso/exchange',
        body: {'pase': pass, 'binding': binding},
      );
      return SsoSignedIn(Tokens.fromJson(response.json));
    } on Failure catch (failure) {
      // The server refuses a pass as it does a password, and no password was
      // typed here.
      if (failure.kind == FailureKind.invalidCredentials) throw _failed;
      rethrow;
    }
  }
}

/// The page to open and the binding, from the answer to the start of a flow.
(Uri, String) _readStart(Map<String, dynamic> json) {
  if (json case {
    'authorizationUrl': final String address,
    'binding': final String binding,
  }) {
    final page = Uri.tryParse(address);
    // The sheet takes web pages only; anything else could open another app.
    if (page != null &&
        (page.isScheme('https') ||
            (AppConfig.allowHttp && page.isScheme('http')))) {
      return (page, binding);
    }
  }
  throw _failed;
}
