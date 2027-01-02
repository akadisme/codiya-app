import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:http/http.dart' as http;
import 'package:package_info_plus/package_info_plus.dart';
import 'package:url_launcher/url_launcher.dart';
import 'package:webview_flutter/webview_flutter.dart';

import 'config.dart';

/// 홈페이지(그누보드)를 보여주는 화면
class WebTab extends StatefulWidget {
  const WebTab({super.key, required this.initialUrl, required this.onAppLink, this.onPageDone});
  final String initialUrl;

  /// 페이지를 다 불러왔을 때 (로그인 직후 설정 안내용)
  final void Function(String url)? onPageDone;

  /// codiya://inbox 같은 앱 전용 링크
  final void Function(Uri uri) onAppLink;

  @override
  State<WebTab> createState() => WebTabState();
}

class WebTabState extends State<WebTab> {
  late final WebViewController _c;
  int _progress = 0;

  // 아래로 당겨서 새로고침 (앱에서 손가락과 페이지 스크롤 위치를 직접 확인)
  static const _pullTrigger = 100.0;
  double _scrollY = 0;
  double? _startY;
  int _pointers = 0;
  double _pull = 0;
  bool _refreshing = false;

  void _down(PointerDownEvent e) {
    _pointers++;
    _startY = (_pointers == 1 && _scrollY <= 0 && !_refreshing) ? e.position.dy : null;
  }

  void _move(PointerMoveEvent e) {
    final s = _startY;
    if (s == null) return;
    if (_scrollY > 0 || _pointers > 1) {
      _startY = null;
      if (_pull != 0) setState(() => _pull = 0);
      return;
    }
    final d = (e.position.dy - s).clamp(0.0, 170.0);
    if (d != _pull) setState(() => _pull = d);
  }

  void _up(PointerEvent e) {
    _pointers = (_pointers - 1).clamp(0, 10);
    if (_startY != null && _pull >= _pullTrigger) {
      setState(() => _refreshing = true);
      _c.reload();
      Future.delayed(const Duration(seconds: 8), () {
        if (mounted && _refreshing) setState(() => _refreshing = false);
      });
    }
    _startY = null;
    if (_pull != 0) setState(() => _pull = 0);
  }

  @override
  void initState() {
    super.initState();
    _c = WebViewController()
      ..setJavaScriptMode(JavaScriptMode.unrestricted)
      ..setBackgroundColor(Colors.white)
      ..setNavigationDelegate(NavigationDelegate(
        onProgress: (p) {
          if (mounted) setState(() => _progress = p);
        },
        onPageStarted: (_) => _scrollY = 0,
        onPageFinished: (u) {
          if (mounted && _refreshing) setState(() => _refreshing = false);
          widget.onPageDone?.call(u);
        },
        onNavigationRequest: (req) => _decide(req.url),
      ))
      ..setOnScrollPositionChange((c) => _scrollY = c.y)
      // v1.2.25: 홈페이지 [이미지 저장] → 앱이 직접 갤러리에 저장 (크롬으로 나가지 않고 이 화면 그대로)
      ..addJavaScriptChannel('CodiyaSave', onMessageReceived: (m) => _saveImage(m.message));
    _setup();
  }

  Future<void> _setup() async {
    final ua = await _c.getUserAgent();
    // 앱 버전은 설치된 앱에서 바로 읽어요 (예전엔 1.1.2로 고정돼 있어서 업데이트해도 홈페이지가 "업데이트"로 보였음)
    var ver = '';
    try {
      ver = (await PackageInfo.fromPlatform()).version;
    } catch (_) {}
    await _c.setUserAgent('${ua ?? ''}${ver.isEmpty ? appUserAgentSuffix : ' CodiyaApp/$ver'}${isPopup ? ' CodiyaPopup' : ''}'); // [v1.2.31] 스토어용 표시
    await _c.loadRequest(Uri.parse(widget.initialUrl));
  }

  static const _save = MethodChannel('codiya/save');

  void _snack(String t) {
    if (!mounted) return;
    ScaffoldMessenger.of(context)
      ..hideCurrentSnackBar()
      ..showSnackBar(SnackBar(content: Text(t), duration: const Duration(seconds: 3)));
  }

  /// {"url": 서버에 잠깐 올린 그림 주소, "name": 파일 이름} → 받아서 갤러리(사진 › Codiya)에 저장
  Future<void> _saveImage(String msg) async {
    String url = '', name = 'codiya.png';
    try {
      final j = jsonDecode(msg) as Map<String, dynamic>;
      url = (j['url'] ?? '').toString();
      name = (j['name'] ?? name).toString();
    } catch (_) {}
    if (!url.startsWith('http')) return;
    _snack('사진을 저장하는 중…');
    try {
      final r = await http.get(Uri.parse(url)).timeout(const Duration(seconds: 30));
      final ct = r.headers['content-type'] ?? '';
      if (r.statusCode == 200 && r.bodyBytes.isNotEmpty && (ct.startsWith('image/') || ct.contains('octet-stream'))) {
        final ok = await _save.invokeMethod<bool>('saveImage', {'bytes': r.bodyBytes, 'name': name}) ?? false;
        if (ok) {
          _snack('✅ 갤러리(사진 › Codiya)에 저장했어요');
          return;
        }
      }
    } catch (_) {}
    // 앱에서 저장이 안 되는 휴대폰(안드로이드 9 이하 등)은 예전처럼 휴대폰 브라우저로 저장
    _snack('브라우저가 열리면서 사진이 저장돼요');
    await _launch(url);
  }

  Future<void> load(String url) => _c.loadRequest(Uri.parse(url));

  Future<void> reload() => _c.reload();

  /// 뒤로 갈 페이지가 있으면 뒤로 가고 true
  Future<bool> goBack() async {
    if (await _c.canGoBack()) {
      await _c.goBack();
      return true;
    }
    return false;
  }

  static const _inside = {'http', 'https', 'about', 'data', 'blob', 'javascript'};

  /// [v1.2.31] 스토어용 앱에서 열 수 있는 코디야 주소
  static bool _popupOk(Uri u) {
    final p = u.path;
    if (u.host == 'api.codiya.kr') return true;
    const ok = ['/bbs/login', '/bbs/logout', '/bbs/register', '/bbs/password', '/bbs/member_confirm', '/bbs/member_leave', '/bbs/content.php',
      '/plugin/', '/auth2/', '/appapi/', '/my/app_setting.php', '/my/template', '/my/setting.php', '/my/connect.php', '/my/solapi_connect.php'];
    for (final x in ok) { if (p.startsWith(x)) return true; }
    return false;
  }

  NavigationDecision _decide(String url) {
    final uri = Uri.tryParse(url);
    if (uri == null) return NavigationDecision.prevent;
    // 앱 받기(apk · app.html)는 앱 화면 안에서 내려받을 수 없어서 바깥 인터넷(크롬 등)으로
    if ((uri.scheme == 'http' || uri.scheme == 'https') && (uri.path.toLowerCase().endsWith('.apk') || uri.path.endsWith('/app.html'))) {
      _openExternal(url);
      return NavigationDecision.prevent;
    }
    // [v1.2.31] 스토어용: 코디야 안에서는 로그인 · 콜백문자 · 전화팝업 화면만 (다른 메뉴는 콜백문자 설정으로)
    if (isPopup && (uri.scheme == 'http' || uri.scheme == 'https') && (uri.host == 'codiya.kr' || uri.host.endsWith('.codiya.kr')) && !_popupOk(uri)) {
      load(popupHome);
      return NavigationDecision.prevent;
    }
    if (_inside.contains(uri.scheme)) return NavigationDecision.navigate;
    if (uri.scheme == 'codiya') {
      widget.onAppLink(uri);
      return NavigationDecision.prevent;
    }
    // 전화, 문자, 카카오톡, 카드사·결제 앱 등은 바깥 앱으로
    _openExternal(url);
    return NavigationDecision.prevent;
  }

  Future<void> _openExternal(String url) async {
    if (url.startsWith('intent:')) {
      // 예) intent://pay?x=1#Intent;scheme=ispmobile;package=kvp.jjy.MispAndroid320;end
      final hash = url.indexOf('#Intent;');
      final params = <String, String>{};
      if (hash >= 0) {
        for (final part in url.substring(hash + 8).split(';')) {
          final i = part.indexOf('=');
          if (i > 0) params[part.substring(0, i)] = part.substring(i + 1);
        }
      }
      final scheme = params['scheme'];
      if (scheme != null) {
        final rest = url.startsWith('intent://') ? url.substring(9, hash >= 0 ? hash : url.length) : '';
        if (await _launch('$scheme://$rest')) return;
      }
      final fallback = params['S.browser_fallback_url'];
      if (fallback != null && await _launch(Uri.decodeComponent(fallback))) return;
      final pkg = params['package'];
      if (pkg != null) await _launch('market://details?id=$pkg');
      return;
    }
    if (!await _launch(url) && url.startsWith('market:') == false && mounted) {
      ScaffoldMessenger.of(context).showSnackBar(
        const SnackBar(content: Text('연결할 앱이 설치되어 있지 않아요')),
      );
    }
  }

  Future<bool> _launch(String url) async {
    try {
      return await launchUrl(Uri.parse(url), mode: LaunchMode.externalApplication);
    } catch (_) {
      return false;
    }
  }

  @override
  Widget build(BuildContext context) {
    final ready = _pull >= _pullTrigger;
    final showing = _pull > 8 || _refreshing;
    final top = _refreshing ? 16.0 : (_pull * 0.6 - 44);
    return Stack(
      children: [
        // Listener는 손가락 동작을 가로채지 않고 보기만 해요 (홈페이지 터치는 그대로)
        Listener(
          onPointerDown: _down,
          onPointerMove: _move,
          onPointerUp: _up,
          onPointerCancel: _up,
          child: WebViewWidget(controller: _c),
        ),
        if (_progress < 100)
          LinearProgressIndicator(
            value: _progress / 100,
            minHeight: 2,
            backgroundColor: Colors.transparent,
          ),
        if (showing)
          Positioned(
            top: top,
            left: 0,
            right: 0,
            child: IgnorePointer(
              child: Center(
                child: Material(
                  elevation: 3,
                  shape: const CircleBorder(),
                  color: Colors.white,
                  child: SizedBox(
                    width: 40,
                    height: 40,
                    child: _refreshing
                        ? const Padding(
                            padding: EdgeInsets.all(10),
                            child: CircularProgressIndicator(strokeWidth: 2.4),
                          )
                        : Transform.rotate(
                            angle: _pull / 30,
                            child: Icon(
                              Icons.refresh,
                              color: ready ? const Color(0xFF1F7A4D) : const Color(0xFF088F82),
                            ),
                          ),
                  ),
                ),
              ),
            ),
          ),
      ],
    );
  }
}
