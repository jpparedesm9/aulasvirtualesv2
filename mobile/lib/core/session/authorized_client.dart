/// File: authorized_client.dart
///
/// Requests made with the session of the active account. A feature gets one
/// from `authorizedClientProvider` and never handles a host or a token.
library;

import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../errors/failure.dart';
import '../network/api_client.dart';
import 'accounts_controller.dart';
import 'session_manager.dart';

/// Class: AuthorizedClient
///
/// The client of one account: its server and its tokens, bound together. When
/// the server rejects the access token, it is renewed and the request repeated
/// once.
class AuthorizedClient {
  AuthorizedClient(this._client, this._session, this._accountId);

  final ApiClient _client;
  final SessionManager _session;
  final String _accountId;

  /// Function: get
  ///
  /// Parameters:
  ///
  ///    path - Path under `/bff/app/`.
  ///
  /// Returns:
  ///
  ///    The answer.
  ///
  /// Throws:
  ///
  ///    `Failure` when the request does not succeed.
  Future<ApiResponse> get(String path) =>
      _send((token) => _client.get(path, bearer: token));

  /// Function: post
  ///
  /// Parameters:
  ///
  ///    path - Path under `/bff/app/`.
  ///    body - Sent as JSON.
  ///
  /// Returns:
  ///
  ///    The answer.
  ///
  /// Throws:
  ///
  ///    `Failure` when the request does not succeed.
  Future<ApiResponse> post(String path, {Object? body}) =>
      _send((token) => _client.post(path, body: body, bearer: token));

  Future<ApiResponse> _send(
    Future<ApiResponse> Function(String token) request,
  ) async {
    final token = await _session.accessToken(_accountId);
    try {
      return await request(token);
    } on Failure catch (failure) {
      if (failure.kind != FailureKind.unauthorized) rethrow;
    }
    return request(await _session.refresh(_accountId, stale: token));
  }
}

/// Variable: authorizedClientProvider
///
/// The client of the active account, rebuilt when another one becomes active;
/// null when there is none.
final authorizedClientProvider = Provider<AuthorizedClient?>((ref) {
  final (id, origin) = ref.watch(
    accountsProvider.select((s) => (s.active?.id, s.active?.origin)),
  );
  if (id == null || origin == null) return null;
  return AuthorizedClient(
    ref.watch(apiClientProvider(origin)),
    ref.watch(sessionManagerProvider),
    id,
  );
});
