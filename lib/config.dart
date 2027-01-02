// 앱 전체 설정값
import 'package:flutter/services.dart' show appFlavor;

/// [v1.2.31] 구글 스토어용 '코디야 전화팝업' (전화팝업 + 콜백문자만)
bool get isPopup => appFlavor == 'popup';

/// 스토어용 앱에서 처음 여는 화면 (콜백문자 설정)
const popupHome = 'https://codiya.kr/my/app_setting.php';
const apiBase = 'https://api.codiya.kr';
const siteUrl = 'https://codiya.kr';

/// 홈페이지가 "앱에서 열렸는지" 알 수 있도록 붙이는 표시
const appUserAgentSuffix = ' CodiyaApp/1.2.31';

const memberTypes = {
  'public': '일반인',
  'agent': '분양상담사',
  'adcomp': '광고업체',
  'devco': '시행·대행사',
};
