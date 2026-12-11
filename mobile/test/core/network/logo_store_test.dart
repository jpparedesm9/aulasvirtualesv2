/// File: logo_store_test.dart
///
/// Downloading a logo: the one request that goes to a host other than the
/// institution, so what it sends, where it may go and what it may bring back are
/// checked here.
library;

import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';

import 'package:app/core/network/logo_store.dart';
import 'package:dio/dio.dart';
import 'package:flutter_test/flutter_test.dart';

const _url = 'https://cdn.test/l.png';

/// A 1×1 picture.
final _image = _png(1, 1);

/// The same picture with a mark after its end, to tell copies apart.
List<int> _marked(int mark) => [..._image, mark];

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
    server.serve(_url, _image);
    final first = await store().load(_url);
    expect(first!.bytes, _image);
    expect(first.isSvg, isFalse);

    // A new store, as after a restart.
    final second = await store().load(_url);
    expect(second!.bytes, _image);
    expect(server.requests, hasLength(1));
  });

  test('each address has its own copy', () async {
    server.serve(_url, _marked(1));
    server.serve('$_url?v=2', _marked(2));
    expect((await store().load(_url))!.bytes, _marked(1));
    expect((await store().load('$_url?v=2'))!.bytes, _marked(2));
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
      server.serve(url, _image);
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
    // A real picture followed by filler, so that only its weight is at stake.
    Uint8List weighing(int bytes) => Uint8List(bytes)..setAll(0, _image);
    server.serve(_url, weighing(LogoStore.maxBytes + 1));
    expect(await store().load(_url), isNull);

    server.serve('$_url?v=2', weighing(LogoStore.maxBytes));
    expect(await store().load('$_url?v=2'), isNotNull);
  });

  test('a size announced over the cap is enough to give up', () async {
    server.serve(
      _url,
      _image,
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
    server.serve('https://b.test/3', _image);
    expect((await store().load(_url))!.bytes, _image);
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
    server.serve('https://a.test/4', _image);
    expect(await store().load(_url), isNull);
    expect(server.requests, hasLength(4));
  });

  test('no credentials or cookies travel', () async {
    server.redirect(_url, 'https://a.test/1');
    server.serve('https://a.test/1', _image);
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
    server.serve(_url, _image);
    expect(await store().load(_url), isNotNull);
  });

  test('a disk that cannot be used does not hide the logo', () async {
    server.serve(_url, _image);
    final broken = LogoStore(
      directory: () async => throw const FileSystemException('no disk'),
      adapter: server,
      allowHttp: false,
    );
    expect((await broken.load(_url))!.bytes, _image);
  });

  Iterable<File> copies() => dir.listSync(recursive: true).whereType<File>();

  Future<LogoImage?> loadServed(List<int> bytes, {String type = 'image/png'}) {
    final url = '$_url?n=${server.requests.length}';
    server.serve(url, bytes, headers: {'content-type': type});
    return store().load(url);
  }

  // A flat 30000×30000 PNG weighs a few hundred KB, within the size cap, and
  // takes 3.6 GB once decoded.
  test('a picture too large to decode is refused and not kept', () async {
    server.serve(_url, _png(30000, 30000));
    expect(await store().load(_url), isNull);
    expect(copies(), isEmpty);
  });

  test('the budget is 4096 × 4096 pixels, whatever the shape', () async {
    // These have no pixels behind their header: they pass only if the header is
    // all that is read.
    expect(await loadServed(_png(4096, 4096)), isNotNull);
    expect(await loadServed(_png(8192, 2048)), isNotNull);
    expect(await loadServed(_png(4096, 4097)), isNull);
    expect(await loadServed(_png(100000, 200)), isNull);
  });

  test('the budget applies to other formats too', () async {
    expect(await loadServed(_gif(1, 1), type: 'image/gif'), isNotNull);
    expect(await loadServed(_gif(30000, 30000), type: 'image/gif'), isNull);
  });

  test('a large picture already on disk is not handed out', () async {
    server.serve(_url, _image);
    await store().load(_url);
    // As a version without the check would have left it.
    copies().single.writeAsBytesSync(_png(30000, 30000));
    expect(await store().load(_url), isNull);
    expect(server.requests, hasLength(1));
  });

  test('a file whose size cannot be read is refused', () async {
    expect(await loadServed(utf8.encode('%PDF-1.7')), isNull);
    expect(copies(), isEmpty);
  });

  // The drawing library decodes the pictures inside an SVG at their full size.
  group('an SVG', () {
    Future<LogoImage?> load(String svg) =>
        loadServed(utf8.encode(svg), type: 'image/svg+xml');

    test('may hold a small picture', () async {
      expect(await load(_svg([_image])), isNotNull);
    });

    test('may mention images without holding any', () async {
      const svg =
          '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10">'
          '<!-- no image here --><rect width="1" height="1"/></svg>';
      expect(await load(svg), isNotNull);
    });

    test('may not hide a large one', () async {
      expect(await load(_svg([_png(30000, 30000)])), isNull);
      expect(copies(), isEmpty);
    });

    test('may not hide it behind a character reference', () async {
      expect(
        await load(_svg([_png(30000, 30000)], scheme: '&#100;ata')),
        isNull,
      );
    });

    test('may not exceed the budget with several', () async {
      expect(await load(_svg([_png(4096, 2049), _png(4096, 2050)])), isNull);
    });

    // The drawing library renders the tile of a pattern at its declared size:
    // these few bytes ask for 256 MB.
    test('may not use a pattern', () async {
      expect(await load(_patterned()), isNull);
      expect(copies(), isEmpty);
    });

    test('may mention patterns without using any', () async {
      const svg =
          '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10">'
          '<!-- no pattern here --><rect width="1" height="1"/></svg>';
      expect(await load(svg), isNotNull);
    });

    test('already on disk is not handed out if it uses a pattern', () async {
      server.serve(
        _url,
        '<svg/>'.codeUnits,
        headers: {'content-type': 'image/svg+xml'},
      );
      await store().load(_url);
      // As a version without the check would have left it.
      copies().single.writeAsStringSync(_patterned());
      expect(await store().load(_url), isNull);
      expect(server.requests, hasLength(1));
    });
  });
}

/// A small SVG filling a square with a pattern of 8192×8192.
String _patterned() =>
    '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10">'
    '<defs><pattern id="p" width="8192" height="8192" '
    'patternUnits="userSpaceOnUse"><rect width="1" height="1"/></pattern></defs>'
    '<rect width="10" height="10" fill="url(#p)"/></svg>';

/// An SVG drawing the given PNG files.
String _svg(List<List<int>> pictures, {String scheme = 'data'}) => [
  '<svg xmlns="http://www.w3.org/2000/svg" ',
  'xmlns:xlink="http://www.w3.org/1999/xlink" viewBox="0 0 10 10">',
  for (final picture in pictures)
    '<image width="10" height="10" '
        'xlink:href="$scheme:image/png;base64,${base64Encode(picture)}"/>',
  '</svg>',
].join();

/// A PNG whose header announces the given size, followed by the data of a single
/// transparent pixel: complete at 1×1, a mere claim at any other size.
Uint8List _png(int width, int height) {
  List<int> chunk(String type, List<int> data) {
    final body = [...type.codeUnits, ...data];
    return [..._uint32(data.length), ...body, ..._uint32(_crc32(body))];
  }

  return Uint8List.fromList([
    0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
    // 8 bits per channel, RGBA.
    ...chunk('IHDR', [..._uint32(width), ..._uint32(height), 8, 6, 0, 0, 0]),
    ...chunk('IDAT', zlib.encode([0, 0, 0, 0, 0])),
    ...chunk('IEND', const []),
  ]);
}

/// A GIF of one frame announcing the given size.
Uint8List _gif(int width, int height) {
  final size = [width & 0xFF, width >> 8, height & 0xFF, height >> 8];
  return Uint8List.fromList([
    ...'GIF89a'.codeUnits,
    ...size, 0x80, 0, 0,
    // Two colors: black and white.
    0, 0, 0, 255, 255, 255,
    // The frame, and its data.
    0x2C, 0, 0, 0, 0, ...size, 0,
    2, 2, 0x44, 0x01, 0,
    0x3B,
  ]);
}

List<int> _uint32(int value) => [
  for (var shift = 24; shift >= 0; shift -= 8) (value >> shift) & 0xFF,
];

/// The checksum that closes each chunk of a PNG.
int _crc32(List<int> bytes) {
  var crc = 0xFFFFFFFF;
  for (final byte in bytes) {
    crc ^= byte;
    for (var bit = 0; bit < 8; bit++) {
      crc = crc.isOdd ? 0xEDB88320 ^ (crc >> 1) : crc >> 1;
    }
  }
  return crc ^ 0xFFFFFFFF;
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
