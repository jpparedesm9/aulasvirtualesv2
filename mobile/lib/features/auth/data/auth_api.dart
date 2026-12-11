/// File: auth_api.dart
///
/// Signing in to one institution. The password goes from the screen to the
/// request and is kept nowhere.
library;

import '../../../core/errors/failure.dart';
import '../../../core/network/api_client.dart';
import '../../../core/session/session_manager.dart';

/// Class: AuthApi
///
/// Asks the server of one institution how to sign in, and signs in.
class AuthApi {
  AuthApi(this._client);

  final ApiClient _client;

  /// Function: methods
  ///
  /// The ways into the institution.
  ///
  /// Returns:
  ///
  ///    Their names, such as `local` (user and password) or `google`.
  ///
  /// Throws:
  ///
  ///    `Failure` when they could not be asked.
  Future<List<String>> methods() async {
    final json = (await _client.get('public/auth-methods')).json;
    return switch (json['methods']) {
      final List<dynamic> methods => methods.whereType<String>().toList(),
      _ => throw const Failure(FailureKind.unknown),
    };
  }

  /// Function: login
  ///
  /// Signs in with user and password.
  ///
  /// Parameters:
  ///
  ///    user - E-mail or user name.
  ///    password - The password.
  ///
  /// Returns:
  ///
  ///    The tokens of the new session, for `SessionManager.completeSignIn`.
  ///
  /// Throws:
  ///
  ///    `Failure` when the server refuses or could not be reached.
  Future<Tokens> login(String user, String password) async {
    final response = await _client.post(
      'auth/login',
      body: {'login': user, 'password': password},
    );
    return Tokens.fromJson(response.json);
  }
}
