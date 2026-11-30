package kr.co.hkai.mitora

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri

/** Tailscale 앱 설치·연결 상태 확인과 실행 도우미 */
object Ts {
    const val PKG = "com.tailscale.ipn"

    fun installed(c: Context): Boolean = try {
        c.packageManager.getPackageInfo(PKG, 0); true
    } catch (e: Exception) { false }

    @Suppress("DEPRECATION")
    private fun caps(c: Context): List<NetworkCapabilities> {
        val cm = c.getSystemService(ConnectivityManager::class.java) ?: return emptyList()
        return cm.allNetworks.mapNotNull { cm.getNetworkCapabilities(it) }
    }

    /** VPN(Tailscale) 연결이 켜져 있는지 */
    fun vpnOn(c: Context): Boolean = caps(c).any { it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) }

    /** 와이파이에 연결되어 있는지 (VPN이 켜져 있어도 실제 와이파이 여부) */
    fun onWifi(c: Context): Boolean = caps(c).any { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) }

    fun install(a: Activity) {
        try { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$PKG"))) }
        catch (e: Exception) { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$PKG"))) }
    }

    /** Tailscale 앱 열기 (없으면 설치 화면) */
    fun open(a: Activity) {
        val i = a.packageManager.getLaunchIntentForPackage(PKG)
        if (i != null) a.startActivity(i) else install(a)
    }
}
