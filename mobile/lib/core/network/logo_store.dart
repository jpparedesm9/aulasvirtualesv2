/// File: logo_store.dart
///
/// Institution logos: downloaded once, then read from disk.
///
/// A logo lives in a file store, so this is the only request of the app to a
/// host other than the institution. It carries no token and no cookie, speaks
/// `https`, stops at a size cap, and what comes back is only ever decoded as an
/// image, and only if decoding it fits in memory.
library;

import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';
import 'dart:ui' show ImageDescriptor, ImmutableBuffer;

import 'package:crypto/crypto.dart';
import 'package:dio/dio.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:path_provider/path_provider.dart';
import 'package:vector_graphics_compiler/vector_graphics_compiler.dart'
    show parseWithoutOptimizers;

import '../config/app_config.dart';
import 'api_client.dart';

/// Class: LogoImage
///
/// A downloaded logo, not decoded yet: the bytes may turn out not to be an
/// image.
class LogoImage {
  const LogoImage(this.bytes, {required this.isSvg});

  /// Variable: bytes
  ///
  /// The file as it came.
  final Uint8List bytes;

  /// Variable: isSvg
  ///
  /// Whether it is a vector drawing, which needs another decoder.
  final bool isSvg;
}

/// Class: LogoStore
///
/// Gets logos by their address, keeping a copy on disk.
class LogoStore {
  /// Function: LogoStore
  ///
  /// Parameters:
  ///
  ///    directory - Where the copies go; the system may empty it.
  ///    adapter - Transport to use instead of the network, for tests.
  ///    allowHttp - Whether `localhost` and `*.localhost` may be plain `http`.
  LogoStore({
    required this._directory,
    HttpClientAdapter? adapter,
    required this._allowHttp,
  }) : _dio = Dio(
         BaseOptions(
           connectTimeout: const Duration(seconds: 10),
           receiveTimeout: const Duration(seconds: 20),
           // Followed by hand, to check each address before asking it.
           followRedirects: false,
           validateStatus: (_) => true,
           // Read as it arrives, to stop at the cap.
           responseType: ResponseType.stream,
         ),
       ) {
    if (adapter != null) _dio.httpClientAdapter = adapter;
  }

  /// Constant: maxBytes
  ///
  /// The largest logo accepted.
  static const maxBytes = 5 * 1024 * 1024;

  /// Constant: maxPixels
  ///
  /// The most pixels a logo may have once decoded; in an SVG, those of all the
  /// pictures inside it together.
  static const maxPixels = 4096 * 4096;

  static const _maxRedirects = 3;

  final Future<Directory> Function() _directory;
  final bool _allowHttp;
  final Dio _dio;

  /// Function: load
  ///
  /// The logo at an address, from disk if it was downloaded before. A new logo
  /// has a new address, so a copy never goes stale.
  ///
  /// Parameters:
  ///
  ///    url - Absolute address of the logo.
  ///
  /// Returns:
  ///
  ///    The logo, or null on any problem: a refused address, no connection, an
  ///    error status, a file over `maxBytes`, a picture over `maxPixels` or one
  ///    whose size cannot be read, or an SVG using a pattern.
  Future<LogoImage?> load(String url) async {
    final address = Uri.tryParse(url);
    if (address == null || !_allowed(address)) return null;
    final key = sha256.convert(utf8.encode(url)).toString();
    final saved = await _read(key);
    // Checked too: the copy may come from a version that did not.
    if (saved != null) return await _fitsInMemory(saved) ? saved : null;
    try {
      final image = await _download(address);
      if (image == null || !await _fitsInMemory(image)) return null;
      await _write(key, image);
      return image;
    } catch (_) {
      return null;
    }
  }

  /// Whether an address may be asked. Credentials in it are refused because the
  /// HTTP client would send them as an `Authorization` header.
  bool _allowed(Uri url) =>
      url.host.isNotEmpty &&
      url.userInfo.isEmpty &&
      switch (url.scheme) {
        'https' => true,
        'http' =>
          _allowHttp &&
              (url.host == 'localhost' || url.host.endsWith('.localhost')),
        _ => false,
      };

  Future<LogoImage?> _download(Uri address) async {
    var url = address;
    for (var redirects = 0; redirects <= _maxRedirects; redirects++) {
      final connection = CancelToken();
      try {
        final response = await _dio.getUri<ResponseBody>(
          url,
          cancelToken: connection,
        );
        switch (response.statusCode) {
          case 200:
            return await _readBody(response);
          case 301 || 302 || 303 || 307 || 308:
            final location = response.headers['location']?.firstOrNull;
            if (location == null) return null;
            url = url.resolve(location);
            if (!_allowed(url)) return null;
          default:
            return null;
        }
      } finally {
        // Drops whatever of the body was not read.
        connection.cancel();
      }
    }
    return null;
  }

  Future<LogoImage?> _readBody(Response<ResponseBody> response) async {
    final announced = int.tryParse(
      response.headers['content-length']?.firstOrNull ?? '',
    );
    if (announced != null && announced > maxBytes) return null;

    final bytes = BytesBuilder();
    await for (final chunk in response.data!.stream) {
      bytes.add(chunk);
      if (bytes.length > maxBytes) return null;
    }
    if (bytes.isEmpty) return null;

    final type = response.headers['content-type']?.firstOrNull ?? '';
    return LogoImage(
      bytes.takeBytes(),
      isSvg: type.toLowerCase().startsWith('image/svg+xml'),
    );
  }

  /// The file of a copy; the extension remembers which decoder it needs.
  File _file(Directory directory, String key, {required bool isSvg}) =>
      File('${directory.path}/logos/$key.${isSvg ? 'svg' : 'img'}');

  /// The copy on disk, or null. A disk that fails counts as having none.
  Future<LogoImage?> _read(String key) async {
    try {
      final directory = await _directory();
      for (final isSvg in const [false, true]) {
        final file = _file(directory, key, isSvg: isSvg);
        if (await file.exists()) {
          return LogoImage(await file.readAsBytes(), isSvg: isSvg);
        }
      }
    } catch (_) {
      // It will be downloaded again.
    }
    return null;
  }

  /// Keeps a copy, as far as possible. It is renamed into place once complete,
  /// so half a file is never read.
  Future<void> _write(String key, LogoImage image) async {
    try {
      final file = _file(await _directory(), key, isSvg: image.isSvg);
      await file.parent.create(recursive: true);
      final partial = File('${file.path}.part');
      await partial.writeAsBytes(image.bytes, flush: true);
      await partial.rename(file.path);
    } catch (_) {
      // The logo is still shown; it will be downloaded again next time.
    }
  }
}

/// Whether drawing a logo takes a reasonable amount of memory, which its weight
/// does not tell: a flat picture compresses to almost nothing, and a PNG or GIF
/// is decoded whole even when shown small. Only headers are read, no pixels. A
/// logo that cannot be measured does not fit, nor does an SVG using a pattern.
Future<bool> _fitsInMemory(LogoImage logo) async {
  try {
    final pictures = logo.isSvg ? _picturesInside(logo.bytes) : [logo.bytes];
    if (pictures == null) return false;
    var pixels = 0;
    for (final picture in pictures) {
      pixels += await _pixelsOf(picture);
      if (pixels > LogoStore.maxPixels) return false;
    }
    return true;
  } catch (_) {
    return false;
  }
}

/// The pictures embedded in an SVG, which the renderer decodes at full size, or
/// null if it uses a pattern: the renderer draws the tile of one at whatever size
/// it declares. The parser is the one the renderer uses, so neither can be
/// spelled in a way that only the renderer understands.
Iterable<Uint8List>? _picturesInside(Uint8List svg) {
  final source = utf8.decode(svg, allowMalformed: true);
  // The name of an element cannot be escaped: without these words there is no
  // picture and no pattern, and most logos need no parsing.
  if (!source.contains('image') && !source.contains('pattern')) return const [];
  final drawing = parseWithoutOptimizers(source);
  if (drawing.patternData.isNotEmpty) return null;
  return drawing.images.map((image) => image.data);
}

/// The pixels an image file announces in its header.
Future<int> _pixelsOf(Uint8List file) async {
  final buffer = await ImmutableBuffer.fromUint8List(file);
  try {
    final header = await ImageDescriptor.encoded(buffer);
    try {
      return header.width * header.height;
    } finally {
      header.dispose();
    }
  } finally {
    buffer.dispose();
  }
}

/// Variable: logoStoreProvider
///
/// The `LogoStore` of the app, with its copies in the cache folder of the system.
final logoStoreProvider = Provider<LogoStore>(
  (ref) => LogoStore(
    directory: getApplicationCacheDirectory,
    adapter: ref.watch(httpAdapterProvider),
    allowHttp: AppConfig.allowHttp,
  ),
);
