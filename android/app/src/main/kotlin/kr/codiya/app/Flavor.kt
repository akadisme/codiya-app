package kr.codiya.app

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/** [v1.2.31] 구글 스토어용 '코디야 전화팝업'(kr.codiya.popup) 인지 · 선언된 권한인지 */
object Flavor {
    fun popup(c: Context) = c.packageName.endsWith(".popup")

    /** 이 앱 설치 파일에 들어 있는 권한만 요청하기 (스토어용은 문자 · 녹음 · 연락처 권한이 없어요) */
    fun declared(c: Context, perm: String): Boolean = try {
        val pi = if (Build.VERSION.SDK_INT >= 33) c.packageManager.getPackageInfo(c.packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()))
                 else @Suppress("DEPRECATION") c.packageManager.getPackageInfo(c.packageName, PackageManager.GET_PERMISSIONS)
        pi.requestedPermissions?.contains(perm) == true
    } catch (_: Exception) { true }
}
