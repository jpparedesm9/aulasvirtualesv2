/// File: connect_screen.dart
///
/// Connecting an institution: the person types its address or scans its QR code,
/// the app checks that it is one, saves it and moves to its login.
library;

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:material_ui/material_ui.dart';

import '../../../core/config/app_config.dart';
import '../../../core/errors/failure.dart';
import '../../../core/errors/failure_messages.dart';
import '../../../core/l10n/gen/app_localizations.dart';
import '../../../core/network/api_client.dart';
import '../../../core/router/routes.dart';
import '../../../core/session/accounts_controller.dart';
import '../../../core/session/institution_api.dart';
import '../../../core/theme/app_colors.dart';
import '../../../core/widgets/error_text.dart';
import '../../../core/widgets/primary_button.dart';
import '../domain/institution_address.dart';

/// Class: ConnectScreen
///
/// The screen at `Routes.connect`. Errors appear under the field.
class ConnectScreen extends ConsumerStatefulWidget {
  const ConnectScreen({super.key});

  @override
  ConsumerState<ConnectScreen> createState() => _ConnectScreenState();
}

class _ConnectScreenState extends ConsumerState<ConnectScreen> {
  final _address = TextEditingController();
  bool _busy = false;

  /// What to say under the field, translated when shown so that it follows a
  /// change of language.
  String Function(AppLocalizations l10n)? _error;

  @override
  void dispose() {
    _address.dispose();
    super.dispose();
  }

  Future<void> _connect() async {
    // The keyboard can ask again while the button is already busy.
    if (_busy) return;
    final origin = parseInstitutionAddress(
      _address.text,
      baseDomain: AppConfig.baseDomain,
      allowHttp: AppConfig.allowHttp,
    );
    if (origin == null) {
      _showInvalidAddress();
      return;
    }
    setState(() {
      _busy = true;
      _error = null;
    });
    try {
      final client = ref.read(apiClientProvider(origin.origin));
      final brand = await InstitutionApi(client).fetchBrand();
      if (!mounted) return;
      await ref.read(accountsProvider.notifier).addInstitution(origin, brand);
      // The router sends someone already signed in to their home instead.
      if (mounted) context.go(Routes.login);
    } on Failure catch (failure) {
      if (mounted) {
        setState(() => _error = (l10n) => failureMessage(l10n, failure));
      }
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  /// Opens the scanner and connects to what it reads, shown in the field.
  Future<void> _scan() async {
    final code = await context.push<String>(Routes.scan);
    // Null when the person came back without scanning anything.
    if (code == null || !mounted) return;
    _address.text = code;
    final fromQr = institutionFromQr(
      code,
      baseDomain: AppConfig.baseDomain,
      allowHttp: AppConfig.allowHttp,
    );
    if (fromQr == null) {
      _showInvalidAddress();
      return;
    }
    await _connect();
  }

  void _showInvalidAddress() =>
      setState(() => _error = (l10n) => l10n.errorAddressInvalid);

  void _showHelp() {
    showModalBottomSheet<void>(
      context: context,
      showDragHandle: true,
      isScrollControlled: true,
      builder: (context) {
        final l10n = AppLocalizations.of(context);
        return SafeArea(
          child: SingleChildScrollView(
            padding: const EdgeInsets.fromLTRB(24, 0, 24, 24),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              mainAxisSize: MainAxisSize.min,
              children: [
                Text(
                  l10n.needHelp,
                  style: Theme.of(context).textTheme.titleMedium,
                ),
                const SizedBox(height: 12),
                Text(l10n.helpBody),
              ],
            ),
          ),
        );
      },
    );
  }

  @override
  Widget build(BuildContext context) {
    final l10n = AppLocalizations.of(context);
    final error = _error;
    return Scaffold(
      appBar: AppBar(
        actions: [
          IconButton(
            key: const Key('settings-button'),
            tooltip: l10n.settingsTitle,
            icon: const Icon(Icons.settings_outlined),
            onPressed: () => context.push(Routes.settings),
          ),
        ],
      ),
      body: SafeArea(
        child: Center(
          // Scrolls with a large font or with the keyboard up.
          child: SingleChildScrollView(
            padding: const EdgeInsets.all(24),
            child: ConstrainedBox(
              constraints: const BoxConstraints(maxWidth: 420),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  Text(
                    l10n.appName,
                    textAlign: TextAlign.center,
                    style: Theme.of(context).textTheme.titleLarge
                        ?.copyWith(color: context.colors.inkMuted),
                  ),
                  const SizedBox(height: 32),
                  TextField(
                    key: const Key('address-field'),
                    controller: _address,
                    readOnly: _busy,
                    keyboardType: TextInputType.url,
                    textInputAction: TextInputAction.go,
                    autocorrect: false,
                    enableSuggestions: false,
                    decoration: InputDecoration(
                      labelText: l10n.addressLabel,
                      hintText: l10n.addressHint,
                      border: const OutlineInputBorder(),
                    ),
                    onSubmitted: (_) => _connect(),
                  ),
                  if (error != null) ...[
                    const SizedBox(height: 8),
                    ErrorText(error(l10n)),
                  ],
                  const SizedBox(height: 16),
                  PrimaryButton(
                    key: const Key('connect-button'),
                    label: l10n.continueButton,
                    busy: _busy,
                    onPressed: _connect,
                  ),
                  const SizedBox(height: 8),
                  OutlinedButton.icon(
                    key: const Key('scan-button'),
                    onPressed: _busy ? null : _scan,
                    icon: const Icon(Icons.qr_code_scanner),
                    label: Text(l10n.scanQr),
                  ),
                  const SizedBox(height: 8),
                  TextButton(
                    key: const Key('help-button'),
                    onPressed: _showHelp,
                    child: Text(l10n.needHelp),
                  ),
                ],
              ),
            ),
          ),
        ),
      ),
    );
  }
}
