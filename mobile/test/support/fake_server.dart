/// File: fake_server.dart
///
/// An in-memory stand-in for an institution server, plugged into `ApiClient` as
/// its HTTP adapter so that tests run without a network.
library;

import 'dart:async';
import 'dart:convert';
import 'dart:typed_data';

import 'package:dio/dio.dart';

/// Class: FakeServer
///
/// Answers each request with the reply registered for its method and path, and
/// keeps every request it received.
class FakeServer implements HttpClientAdapter {
  /// Variable: requests
  ///
  /// Requests received, oldest first.
  final List<RequestOptions> requests = [];

  final _handlers = <String, FutureOr<FakeReply> Function(RequestOptions r)>{};

  /// Function: on
  ///
  /// Registers a route, replacing any earlier one for the same method and path.
  ///
  /// Parameters:
  ///
  ///    method - HTTP method in capitals.
  ///    path - Path under `bff/app/`, such as `public/tenant`.
  ///    handler - Builds the reply for each request to the route.
  void on(
    String method,
    String path,
    FutureOr<FakeReply> Function(RequestOptions r) handler,
  ) => _handlers['$method $path'] = handler;

  /// Function: count
  ///
  /// How many requests reached a route.
  int count(String method, String path) =>
      requests.where((r) => r.method == method && _pathOf(r) == path).length;

  @override
  Future<ResponseBody> fetch(
    RequestOptions options,
    Stream<Uint8List>? requestStream,
    Future<void>? cancelFuture,
  ) async {
    requests.add(options);
    final handler = _handlers['${options.method} ${_pathOf(options)}'];
    final reply = handler == null
        ? FakeReply.html('', status: 404)
        : await handler(options);
    if (reply._offline) {
      throw DioException.connectionError(
        requestOptions: options,
        reason: 'offline',
      );
    }
    return ResponseBody.fromString(
      reply._body,
      reply._status,
      headers: {
        for (final MapEntry(:key, :value) in reply._headers.entries)
          key.toLowerCase(): [value],
      },
    );
  }

  @override
  void close({bool force = false}) {}

  String _pathOf(RequestOptions r) => r.uri.path.replaceFirst('/bff/app/', '');
}

/// Class: FakeReply
///
/// What `FakeServer` answers to one request.
class FakeReply {
  FakeReply._(
    this._status,
    this._body, {
    this._headers = const {},
    this._offline = false,
  });

  /// Function: json
  ///
  /// A JSON answer.
  FakeReply.json(
    Map<String, dynamic> body, {
    int status = 200,
    Map<String, String> headers = const {},
  }) : this._(
         status,
         jsonEncode(body),
         headers: {'content-type': 'application/json', ...headers},
       );

  /// Function: problem
  ///
  /// An error in the `application/problem+json` form the server uses.
  ///
  /// Parameters:
  ///
  ///    status - HTTP status.
  ///    code - Machine-readable error code.
  ///    headers - Extra response headers.
  ///    errors - Per-field errors, each with `field` and `reason`.
  FakeReply.problem(
    int status,
    String code, {
    Map<String, String> headers = const {},
    List<Map<String, String>>? errors,
  }) : this._(
         status,
         jsonEncode({
           'type': 'about:blank',
           'title': code,
           'status': status,
           'code': code,
           'errors': ?errors,
         }),
         headers: {'content-type': 'application/problem+json', ...headers},
       );

  /// Function: html
  ///
  /// A web page, or with an empty body any answer without content.
  FakeReply.html(String body, {int status = 200})
    : this._(status, body, headers: const {'content-type': 'text/html'});

  /// Function: offline
  ///
  /// No answer at all: the connection fails.
  FakeReply.offline() : this._(0, '', offline: true);

  final int _status;
  final String _body;
  final Map<String, String> _headers;
  final bool _offline;
}
