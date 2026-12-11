/// File: api_client.dart
///
/// Calls to the server of one institution, under `/bff/app/`. Every answer
/// becomes an `ApiResponse` or a `Failure`; nothing of `dio` leaves this folder.
///
/// There is no logging on purpose: requests carry passwords and tokens.
library;

import 'dart:convert';
import 'dart:ui';

import 'package:dio/dio.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../errors/failure.dart';

/// Class: ApiResponse
///
/// A successful answer, or a "not modified".
class ApiResponse {
  const ApiResponse({required this.status, this.json = const {}, this.etag});

  /// Variable: status
  ///
  /// HTTP status.
  final int status;

  /// Variable: json
  ///
  /// Body of the answer; empty when there is none.
  final Map<String, dynamic> json;

  /// Variable: etag
  ///
  /// `ETag` header, to send back as `ifNoneMatch` next time.
  final String? etag;

  /// Function: notModified
  ///
  /// Whether the copy the caller already has is still current (304).
  bool get notModified => status == 304;
}

/// Class: ApiClient
///
/// HTTP client bound to one institution, so a token given to it can only travel
/// to that host: absolute paths are refused and redirects are not followed.
class ApiClient {
  /// Function: ApiClient
  ///
  /// Parameters:
  ///
  ///    origin - Scheme, host and port of the institution.
  ///    adapter - Transport to use instead of the network, for tests.
  ApiClient(this.origin, {HttpClientAdapter? adapter})
    : _dio = Dio(
        BaseOptions(
          baseUrl: origin.resolve('/bff/app/').toString(),
          connectTimeout: const Duration(seconds: 10),
          receiveTimeout: const Duration(seconds: 20),
          followRedirects: false,
          validateStatus: (_) => true,
          // Decoded here: a body that is not JSON is an answer to classify, not
          // an exception.
          responseType: ResponseType.plain,
        ),
      ) {
    if (adapter != null) _dio.httpClientAdapter = adapter;
  }

  /// Variable: origin
  ///
  /// The institution this client talks to.
  final Uri origin;

  final Dio _dio;

  /// Function: get
  ///
  /// Parameters:
  ///
  ///    path - Path under `/bff/app/`, such as `public/tenant`.
  ///    bearer - Access token, when the request needs a session.
  ///    ifNoneMatch - `ETag` of the copy the caller has.
  ///
  /// Returns:
  ///
  ///    The answer.
  ///
  /// Throws:
  ///
  ///    `Failure` when the request does not succeed.
  Future<ApiResponse> get(String path, {String? bearer, String? ifNoneMatch}) =>
      _send('GET', path, bearer: bearer, ifNoneMatch: ifNoneMatch);

  /// Function: post
  ///
  /// Parameters:
  ///
  ///    path - Path under `/bff/app/`, such as `auth/login`.
  ///    body - Sent as JSON.
  ///    bearer - Access token, when the request needs a session.
  ///
  /// Returns:
  ///
  ///    The answer.
  ///
  /// Throws:
  ///
  ///    `Failure` when the request does not succeed.
  Future<ApiResponse> post(String path, {Object? body, String? bearer}) =>
      _send('POST', path, body: body, bearer: bearer);

  Future<ApiResponse> _send(
    String method,
    String path, {
    Object? body,
    String? bearer,
    String? ifNoneMatch,
  }) async {
    // `dio` ignores the base URL for an absolute path, which would take the
    // token to whatever host it names.
    if (Uri.tryParse(path)?.hasScheme ?? true) {
      throw const Failure(FailureKind.unknown);
    }
    final Response<String> response;
    try {
      response = await _dio.request<String>(
        path,
        data: body,
        options: Options(
          method: method,
          headers: {
            'Accept': 'application/json',
            'Accept-Language': PlatformDispatcher.instance.locale
                .toLanguageTag(),
            if (bearer != null) 'Authorization': 'Bearer $bearer',
            'If-None-Match': ?ifNoneMatch,
          },
        ),
      );
    } on DioException {
      // No status is rejected, so an exception means no answer arrived.
      throw const Failure(FailureKind.offline);
    }
    return _read(response);
  }
}

/// Turns an answer into an `ApiResponse`, or throws the `Failure` it means.
ApiResponse _read(Response<String> response) {
  final status = response.statusCode ?? 0;
  // Not `Headers.value`: it throws when a server or proxy repeats the header.
  final etag = response.headers['etag']?.firstOrNull;
  if (status == 304) return ApiResponse(status: status, etag: etag);

  // AulasVirtuales never redirects these routes: whoever does is something
  // else, such as a captive portal or a parked domain.
  if (status >= 300 && status < 400) {
    throw const Failure(FailureKind.institutionNotFound);
  }

  final text = response.data ?? '';
  Object? decoded;
  try {
    decoded = text.isEmpty ? <String, dynamic>{} : jsonDecode(text);
  } on FormatException {
    decoded = null;
  }

  if (status >= 200 && status < 300) {
    if (decoded is Map<String, dynamic>) {
      return ApiResponse(status: status, json: decoded, etag: etag);
    }
    // A web page where data was expected.
    throw Failure(
      decoded == null ? FailureKind.institutionNotFound : FailureKind.unknown,
    );
  }
  throw _failureOf(status, decoded, response.headers);
}

/// The failure an error status means, given its decoded body.
Failure _failureOf(int status, Object? body, Headers headers) {
  final problem = body is Map<String, dynamic> ? body : null;
  final code = switch (problem?['code']) {
    final String value => value,
    _ => null,
  };
  Failure of(FailureKind kind) => Failure(kind, code: code);

  if (code == 'TENANT_NOT_FOUND') return of(FailureKind.institutionNotFound);
  if (code == 'MAINTENANCE') return of(FailureKind.maintenance);
  if (status == 429) {
    final seconds = int.tryParse(headers['retry-after']?.firstOrNull ?? '');
    return Failure(
      FailureKind.rateLimited,
      code: code,
      retryAfter: Duration(
        seconds: seconds != null && seconds > 0 ? seconds : 60,
      ),
    );
  }
  if (code == 'UPSTREAM_UNAVAILABLE' || status >= 500) {
    return of(FailureKind.serviceUnavailable);
  }
  // A 4xx that does not speak the error format of the server.
  if (code == null) return of(FailureKind.institutionNotFound);

  return switch (code) {
    'INVALID_CREDENTIALS' => of(FailureKind.invalidCredentials),
    'ACCOUNT_LOCKED' => of(FailureKind.accountLocked),
    'ACCOUNT_SUSPENDED' => of(FailureKind.accountSuspended),
    'UNAUTHORIZED' => of(FailureKind.unauthorized),
    'TOKEN_INVALID' => of(FailureKind.sessionExpired),
    'VALIDATION' => switch (problem?['errors']) {
      [{'field': 'provider', 'reason': final String reason}, ...] => Failure(
        FailureKind.sso,
        code: reason,
      ),
      _ => of(FailureKind.unknown),
    },
    _ => of(FailureKind.unknown),
  };
}

/// Variable: httpAdapterProvider
///
/// Transport of every `ApiClient`; null uses the network. Tests override it.
final httpAdapterProvider = Provider<HttpClientAdapter?>((_) => null);

/// Variable: apiClientProvider
///
/// The `ApiClient` of an institution, keyed by its origin as a string.
final apiClientProvider = Provider.family<ApiClient, String>(
  (ref, origin) =>
      ApiClient(Uri.parse(origin), adapter: ref.watch(httpAdapterProvider)),
);
