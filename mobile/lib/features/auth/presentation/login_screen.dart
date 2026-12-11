/// File: login_screen.dart
///
/// The login of the active institution: who it is, and the ways in, with user and
/// password or through Google or Microsoft.
library;

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:material_ui/material_ui.dart';

import '../../../core/config/url_opener.dart';
import '../../../core/errors/failure.dart';
import '../../../core/errors/failure_messages.dart';
import '../../../core/l10n/gen/app_localizations.dart';
import '../../../core/network/api_client.dart';
import '../../../core/router/routes.dart';
import '../../../core/session/account.dart';
import '../../../core/session/accounts_controller.dart';
import '../../../core/session/institution_api.dart';
import '../../../core/session/institution_brand.dart';
import '../../../core/session/session_manager.dart';
import '../../../core/theme/app_colors.dart';
import '../../../core/widgets/error_text.dart';
import '../../../core/widgets/institution_logo.dart';
import '../../../core/widgets/primary_button.dart';
import '../data/auth_api.dart';
import '../data/sso_sign_in.dart';
import '../data/web_auth.dart';

/// The ways into the institution at an origin; asked again each time the screen
/// is opened.
final _authMethodsProvider = FutureProvider.autoDispose
    .family<List<String>, String>(
      (ref, origin) => AuthApi(ref.watch(apiClientProvider(origin))).methods(),
    );

/// Class: LoginScreen
///
/// The screen at `Routes.login`, for the active account. It paints the saved name
/// and logo at once and brings them up to date behind. Signing in does not
/// navigate: the router leaves this screen when the account has a session.
class LoginScreen extends ConsumerStatefulWidget {
  const LoginScreen({super.key});

  @override
  ConsumerState<LoginScreen> createState() => _LoginScreenState();
}

class _LoginScreenState extends ConsumerState<LoginScreen> {
  final _user = TextEditingController();
  final _password = TextEditingController();
  bool _busy = false;

  /// The provider being signed in with; null for user and password.
  String? _provider;

  /// What to say above the button, translated when shown so that it follows a
  /// change of language.
  String Function(AppLocalizations l10n)? _error;

  @override
  void initState() {
    super.initState();
    final account = ref.read(accountsProvider).active;
    if (account != null) _refreshBrand(account);
  }

  @override
  void dispose() {
    _user.dispose();
    _password.dispose();
    super.dispose();
  }

  /// Saves the name and logo of the institution if they changed. A failure is
  /// ignored: what is saved stays on screen.
  Future<void> _refreshBrand(Account account) async {
    final client = ref.read(apiClientProvider(account.origin));
    final InstitutionBrand? brand;
    try {
      brand = await InstitutionApi(client).refreshBrand(account);
    } on Failure {
      return;
    }
    if (brand == null || !mounted) return;
    // Applied to the account as it is now: its session may have changed while
    // the institution was asked. A host that now claims to be another
    // institution changes nothing.
    final current = ref.read(accountsProvider).byId(account.id);
    if (current == null || current.tenantId != brand.tenantId) return;
    await ref.read(accountsProvider.notifier).save(current.withBrand(brand));
  }

  Future<void> _signIn(Account account) async {
    final user = _user.text.trim();
    final password = _password.text;
    if (user.isEmpty || password.isEmpty) return;
    final api = AuthApi(ref.read(apiClientProvider(account.origin)));
    final session = ref.read(sessionManagerProvider);
    await _whileBusy(() async {
      await session.completeSignIn(account.id, await api.login(user, password));
    });
  }

  Future<void> _signInWith(Account account, String provider) async {
    // All bound to this account before the sheet opens: another one may be
    // active, and this screen gone, by the time it closes.
    final sso = SsoSignIn(
      ref.read(apiClientProvider(account.origin)),
      ref.read(webAuthProvider),
    );
    final session = ref.read(sessionManagerProvider);
    await _whileBusy(provider: provider, () async {
      if (await sso.run(provider) case SsoSignedIn(:final tokens)) {
        await session.completeSignIn(account.id, tokens);
      }
    });
  }

  /// Runs one sign-in with every button off, and says why if it fails. While one
  /// is under way another is not started: the keyboard or a second tap can ask
  /// before the buttons turn off.
  Future<void> _whileBusy(
    Future<void> Function() signIn, {
    String? provider,
  }) async {
    if (_busy) return;
    setState(() {
      _busy = true;
      _provider = provider;
      _error = null;
    });
    try {
      await signIn();
    } on Failure catch (failure) {
      if (mounted) {
        setState(() => _error = (l10n) => failureMessage(l10n, failure));
      }
    } finally {
      if (mounted) {
        setState(() {
          _busy = false;
          _provider = null;
        });
      }
    }
  }

  void _changeInstitution() => context.go(
    ref.read(accountsProvider).accounts.length > 1
        ? Routes.institutions
        : Routes.connect,
  );

  @override
  Widget build(BuildContext context) {
    final account = ref.watch(accountsProvider.select((s) => s.active));
    // The router is about to leave: there is no institution to sign in to.
    if (account == null) return const Scaffold();
    final l10n = AppLocalizations.of(context);
    final textTheme = Theme.of(context).textTheme;
    final methods = ref.watch(_authMethodsProvider(account.origin));
    final error = _error;
    return Scaffold(
      appBar: AppBar(
        actions: [
          TextButton(
            key: const Key('change-institution'),
            onPressed: _busy ? null : _changeInstitution,
            child: Text(l10n.change),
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
                  Center(
                    child: InstitutionLogo(
                      name: account.institutionName,
                      logoUrl: account.logoUrl,
                      size: 80,
                    ),
                  ),
                  const SizedBox(height: 16),
                  Text(
                    account.institutionName,
                    textAlign: TextAlign.center,
                    style: textTheme.titleLarge,
                  ),
                  const SizedBox(height: 4),
                  // Where the password is about to be sent.
                  Text(
                    account.host,
                    textAlign: TextAlign.center,
                    style: textTheme.bodySmall?.copyWith(
                      color: context.colors.inkMuted,
                    ),
                  ),
                  const SizedBox(height: 32),
                  AutofillGroup(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.stretch,
                      children: [
                        TextField(
                          key: const Key('login-user'),
                          controller: _user,
                          readOnly: _busy,
                          autofillHints: const [AutofillHints.username],
                          keyboardType: TextInputType.emailAddress,
                          textInputAction: TextInputAction.next,
                          autocorrect: false,
                          enableSuggestions: false,
                          decoration: InputDecoration(
                            labelText: l10n.userLabel,
                            border: const OutlineInputBorder(),
                          ),
                        ),
                        const SizedBox(height: 12),
                        TextField(
                          key: const Key('login-password'),
                          controller: _password,
                          readOnly: _busy,
                          obscureText: true,
                          autofillHints: const [AutofillHints.password],
                          textInputAction: TextInputAction.done,
                          autocorrect: false,
                          enableSuggestions: false,
                          decoration: InputDecoration(
                            labelText: l10n.passwordLabel,
                            border: const OutlineInputBorder(),
                          ),
                          onSubmitted: (_) => _signIn(account),
                        ),
                      ],
                    ),
                  ),
                  if (error != null) ...[
                    const SizedBox(height: 8),
                    ErrorText(error(l10n)),
                  ],
                  const SizedBox(height: 16),
                  PrimaryButton(
                    key: const Key('login-submit'),
                    label: l10n.signIn,
                    busy: _busy && _provider == null,
                    onPressed: _busy ? null : () => _signIn(account),
                  ),
                  const SizedBox(height: 8),
                  TextButton(
                    key: const Key('forgot-password'),
                    onPressed: _busy
                        ? null
                        : () => ref.read(urlOpenerProvider)(
                            Uri.parse(account.origin)
                                .resolve('/forgot-password'),
                          ),
                    child: Text(l10n.forgotPassword),
                  ),
                  for (final (provider, label) in [
                    ('google', l10n.continueWithGoogle),
                    ('microsoft', l10n.continueWithMicrosoft),
                  ])
                    if (methods.value?.contains(provider) ?? false) ...[
                      const SizedBox(height: 8),
                      OutlinedButton(
                        key: Key('sso-$provider'),
                        style: OutlinedButton.styleFrom(
                          minimumSize: const Size(48, 48),
                        ),
                        onPressed: _busy
                            ? null
                            : () => _signInWith(account, provider),
                        child: Text(
                          _provider == provider ? l10n.signingIn : label,
                        ),
                      ),
                    ],
                  // Without the list of ways in, the password form still works.
                  if (methods.error case final failure?) ...[
                    const SizedBox(height: 16),
                    ErrorText(
                      failureMessage(
                        l10n,
                        failure is Failure
                            ? failure
                            : const Failure(FailureKind.unknown),
                      ),
                    ),
                    TextButton(
                      key: const Key('methods-retry'),
                      onPressed: _busy || methods.isLoading
                          ? null
                          : () => ref.invalidate(
                              _authMethodsProvider(account.origin),
                            ),
                      child: Text(l10n.retry),
                    ),
                  ],
                ],
              ),
            ),
          ),
        ),
      ),
    );
  }
}
