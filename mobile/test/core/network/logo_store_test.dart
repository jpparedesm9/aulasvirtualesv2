/// File: logo_store_test.dart
///
/// Downloading a logo: the one request that goes to a host other than the
/// institution, so what it sends and where it may go are checked here.
library;

import 'dart:io';
import 'dart:typed_data';

import 'package:app/core/network/logo_store.dart';
import 'package:dio/dio.dart';
import 'package:flutter_test/flutter_test.dart';

const _url = 'https://cdn.test/l.png';

void main() {
  late Directory dir;
  late _FileServer server;
  setUp(() {
    dir = Directory.systemTemp.createTempSync('logos');
    server = _FileServer();
  });
  tearDown(() => dir.deleteSync(recursive: true));

  LogoStore store({bool allowHttp = false}) => LogoStore(
    directory: () async => dir,
    adapter: server,
    allowHttp: allowHttp,
  );

  test('an https image is downloaded once and then read from disk', () async {
    server.serve(_url, [1, 2, 3]);
    final first = await store().load(_url);
    expect(first!.bytes, [1, 2, 3]);
    expect(first.isSvg, isFalse);

    // A new store, as after a restart.
    final second = await store().load(_url);
    expect(second!.bytes, [1, 2, 3]);
    expect(server.requests, hasLength(1));
  });

  test('each address has its own copy', () async {
    server.serve(_url, [1]);
    server.serve('$_url?v=2', [2]);
    expect((await store().load(_url))!.bytes, [1]);
    expect((await store().load('$_url?v=2'))!.bytes, [2]);
  });

  test('http is not requested', () async {
    expect(await store().load('http://cdn.test/l.png'), isNull);
    expect(server.requests, isEmpty);
  });

  test('allowing http only reaches local hosts', () async {
    for (final url in [
      'http://localhost:9000/l.png',
      'http://files.localhost/l.png',
    ]) {
      server.serve(url, [1]);
      expect(await store(allowHttp: true).load(url), isNotNull, reason: url);
    }
    expect(server.requests, hasLength(2));
    for (final url in [
      'http://cdn.test/l.png',
      'http://localhost.evil.test/l.png',
    ]) {
      expect(await store(allowHttp: true).load(url), isNull, reason: url);
    }
    expect(server.requests, hasLength(2));
  });

  test('what is not a web address is not requested', () async {
    for (final url in [
      '',
      'l.png',
      '/l.png',
      'file:///etc/passwd',
      'data:image/png;base64,AAAA',
      'https://',
      'https://[nope',
    ]) {
      expect(await store().load(url), isNull, reason: url);
    }
    expect(server.requests, isEmpty);
  });

  test('credentials in the address are not sent', () async {
    // The HTTP client would turn them into an `Authorization` header.
    expect(await store().load('https://ana:clave@cdn.test/l.png'), isNull);
    expect(server.requests, isEmpty);
  });

  test('the size cap', () async {
    server.serve(_url, Uint8List(LogoStore.maxBytes + 1));
    expect(await store().load(_url), isNull);

    server.serve('$_url?v=2', Uint8List(LogoStore.maxBytes));
    expect(await store().load('$_url?v=2'), isNotNull);
  });

  test('a size announced over the cap is enough to give up', () async {
    server.serve(
      _url,
      [1],
      headers: {'content-length': '${LogoStore.maxBytes + 1}'},
    );
    expect(await store().load(_url), isNull);
  });

  test('a redirect to http is not followed', () async {
    server.redirect(_url, 'http://evil.test/x');
    expect(await store().load(_url), isNull);
    expect(server.requests, hasLength(1));
  });

  test('a redirect with credentials is not followed', () async {
    server.redirect(_url, 'https://ana:clave@other.test/x');
    expect(await store().load(_url), isNull);
    expect(server.requests, hasLength(1));
  });

  test('up to three redirects are followed', () async {
    server.redirect(_url, 'https://a.test/1');
    server.redirect('https://a.test/1', '/2');
    server.redirect('https://a.test/2', 'https://b.test/3');
    server.serve('https://b.test/3', [9]);
    expect((await store().load(_url))!.bytes, [9]);
    expect(server.requests, hasLength(4));
    for (final request in server.requests) {
      expect(request.followRedirects, isFalse);
    }
  });

  test('a fourth redirect is one too many', () async {
    server.redirect(_url, 'https://a.test/1');
    server.redirect('https://a.test/1', 'https://a.test/2');
    server.redirect('https://a.test/2', 'https://a.test/3');
    server.redirect('https://a.test/3', 'https://a.test/4');
    server.serve('https://a.test/4', [9]);
    expect(await store().load(_url), isNull);
    expect(server.requests, hasLength(4));
  });

  test('no credentials or cookies travel', () async {
    server.redirect(_url, 'https://a.test/1');
    server.serve('https://a.test/1', [1]);
    await store().load(_url);
    for (final request in server.requests) {
      final names = request.headers.keys.map((k) => k.toLowerCase());
      expect(names, isNot(contains('authorization')));
      expect(names, isNot(contains('cookie')));
    }
  });

  test('an SVG is told apart, also when read from disk', () async {
    server.serve(
      _url,
      '<svg/>'.codeUnits,
      headers: {'content-type': 'image/svg+xml; charset=utf-8'},
    );
    expect((await store().load(_url))!.isSvg, isTrue);
    expect((await store().load(_url))!.isSvg, isTrue);
    expect(server.requests, hasLength(1));
  });

  test('an error, an empty body or no connection give null', () async {
    expect(await store().load(_url), isNull);
    server.serve(_url, []);
    expect(await store().load(_url), isNull);
    server.offline = true;
    expect(await store().load(_url), isNull);
  });

  test('a failure is not remembered', () async {
    expect(await store().load(_url), isNull);
    server.serve(_url, [1]);
    expect(await store().load(_url), isNotNull);
  });

  test('a disk that cannot be used does not hide the logo', () async {
    server.serve(_url, [1]);
    final broken = LogoStore(
      directory: () async => throw const FileSystemException('no disk'),
      adapter: server,
      allowHttp: false,
    );
    expect((await broken.load(_url))!.bytes, [1]);
  });
}

/// Serves files by their full address; anything else is a 404.
class _FileServer implements HttpClientAdapter {
  final requests = <RequestOptions>[];
  final _replies = <String, ResponseBody Function()>{};
  bool offline = false;

  void serve(
    String url,
    List<int> bytes, {
    Map<String, String> headers = const {},
  }) => _replies[url] = () => ResponseBody.fromBytes(
    bytes,
    200,
    headers: {
      for (final MapEntry(:key, :value) in {
        'content-type': 'image/png',
        ...headers,
      }.entries)
        key: [value],
    },
  );

  void redirect(String url, String to) => _replies[url] = () =>
      ResponseBody.fromString(
        '',
        302,
        headers: {
          'location': [to],
        },
      );

  @override
  Future<ResponseBody> fetch(
    RequestOptions options,
    Stream<Uint8List>? requestStream,
    Future<void>? cancelFuture,
  ) async {
    requests.add(options);
    if (offline) {
      throw DioException.connectionError(
        requestOptions: options,
        reason: 'offline',
      );
    }
    return _replies[options.uri.toString()]?.call() ??
        ResponseBody.fromString('', 404);
  }

  @override
  void close({bool force = false}) {}
}
