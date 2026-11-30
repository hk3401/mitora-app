package kr.co.hkai.mitora

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.*
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import java.io.File

/**
 * MITORA AI 비서 - 안드로이드 앱
 * PC에서 실행 중인 MITORA 서버에 접속하는 앱입니다.
 * 처음 한 번 PC 화면의 QR 코드를 찍으면 주소와 접속코드가 저장됩니다.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var web: WebView
    private lateinit var root: FrameLayout
    private var connectView: View? = null
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var triedAlt = false
    private var failedUrl = ""
    private var remoteView: View? = null
    private var waitVpn = false
    // v1.5.0: 폴더블(Z 폴드·플립) 화면 크기 변화 대응 — 넓은 화면에서는 가운데 정렬
    private var connectBox: View? = null
    private var remoteBox: View? = null
    private fun sidePad(base: Int): Int {
        val dp = resources.displayMetrics.density
        val w = resources.configuration.screenWidthDp
        val extra = if (w > 560) (w - 520) / 2 else 0
        return ((base + extra) * dp).toInt()
    }
    private fun fitBoxes() {
        connectBox?.let { it.setPadding(sidePad(28), it.paddingTop, sidePad(28), it.paddingBottom) }
        remoteBox?.let { it.setPadding(sidePad(20), it.paddingTop, sidePad(20), it.paddingBottom) }
    }
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        fitBoxes()
    }

    /** 저장된 두 주소(매장 와이파이 / Tailscale) 중 지금 실패한 것이 아닌 쪽을 돌려준다 */
    private fun altUrl(failed: String): String? {
        val lan = prefs.getString("url", "") ?: ""
        val ts = prefs.getString("ts_url", "") ?: ""
        if (ts.isEmpty()) return null
        val fh = Uri.parse(failed).host
        return when (fh) {
            Uri.parse(lan).host -> ts
            Uri.parse(ts).host -> lan
            else -> null
        }
    }
    private var cameraUri: Uri? = null
    private val prefs by lazy { getSharedPreferences("mitora", MODE_PRIVATE) }

    private val pickFiles = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val cb = fileCallback ?: return@registerForActivityResult
        fileCallback = null
        if (res.resultCode != Activity.RESULT_OK) { cb.onReceiveValue(null); return@registerForActivityResult }
        val data = res.data
        val uris = mutableListOf<Uri>()
        data?.clipData?.let { clip -> for (i in 0 until clip.itemCount) uris.add(clip.getItemAt(i).uri) }
        data?.data?.let { uris.add(it) }
        if (uris.isEmpty()) cameraUri?.let { uris.add(it) }
        cb.onReceiveValue(if (uris.isEmpty()) null else uris.toTypedArray())
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = FrameLayout(this)
        web = WebView(this)
        root.addView(web, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        setContentView(root)

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            mediaPlaybackRequiresUserGesture = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        }
        web.webViewClient = object : WebViewClient() {
            override fun onReceivedError(view: WebView, req: WebResourceRequest, err: WebResourceError) {
                if (!req.isForMainFrame) return
                failedUrl = req.url.toString()
                // 매장 와이파이 주소 ↔ Tailscale(외부) 주소 자동 전환
                val alt = altUrl(req.url.toString())
                if (alt != null && !triedAlt) {
                    triedAlt = true
                    Toast.makeText(this@MainActivity, "다른 경로(${if (alt.contains("100.")) "외부 Tailscale" else "매장 와이파이"})로 연결합니다", Toast.LENGTH_SHORT).show()
                    view.loadUrl(alt)
                    return
                }
                val hasTs = !(prefs.getString("ts_url", "") ?: "").isEmpty()
                if (hasTs && !Ts.vpnOn(this@MainActivity)) {
                    showRemoteHelper("PC에 연결할 수 없습니다.\n매장 밖이라면 휴대폰의 Tailscale을 켜야 합니다.")
                    return
                }
                if (hasTs && !Ts.onWifi(this@MainActivity)) {
                    showRemoteHelper("Tailscale은 켜져 있지만 PC에 닿지 않습니다.\n① PC가 켜져 있고 비서가 실행 중인지\n② PC의 Tailscale이 '연결됨'인지 (같은 계정)\n③ PC 비서 [설정 › 원격 접속]에서 [③ 매장 밖 접속 허용]을 눌렀는지 확인하세요.")
                    return
                }
                showConnect("PC에 연결할 수 없습니다.\nPC가 켜져 있는지, 같은 와이파이 또는 Tailscale이 켜져 있는지 확인하세요.")
            }
            // v1.5.1: 오류 페이지가 끝나도 triedAlt를 풀지 않음 (와이파이↔Tailscale 주소를 끝없이 오가던 문제)
            override fun onPageFinished(view: WebView, url: String) { if (url != failedUrl) { triedAlt = false; failedUrl = "" } }
            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                val base = prefs.getString("base", "") ?: ""
                val url = req.url.toString()
                val tsBase = prefs.getString("ts_base", "") ?: ""
                if ((base.isNotEmpty() && url.startsWith(base)) || (tsBase.isNotEmpty() && url.startsWith(tsBase))) return false
                startActivity(Intent(Intent.ACTION_VIEW, req.url))
                return true
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(view: WebView, cb: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = cb
                openChooser(params.isCaptureEnabled, params.mode == FileChooserParams.MODE_OPEN_MULTIPLE)
                return true
            }
        }

        web.addJavascriptInterface(object {
            @JavascriptInterface
            fun reconnect() = runOnUiThread { showConnect("접속 코드가 바뀌었습니다.\nPC의 QR 코드를 다시 찍어 주세요.") }
            @JavascriptInterface
            fun openRemote() = runOnUiThread { showRemoteHelper(null) }
            @JavascriptInterface
            fun remoteStatus(): String = "${if (Ts.installed(this@MainActivity)) 1 else 0}${if (Ts.vpnOn(this@MainActivity)) 1 else 0}${if (Ts.onWifi(this@MainActivity)) 1 else 0}"
        }, "MitoraApp")

        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    remoteView != null && connectView == null && !(prefs.getString("url", "") ?: "").isEmpty() -> closeRemoteHelper()
                    connectView == null && web.canGoBack() -> web.goBack()
                    else -> finish()
                }
            }
        })

        val saved = prefs.getString("url", null)
        if (saved.isNullOrEmpty()) showConnect(null) else web.loadUrl(startUrl())
    }

    /** 와이파이가 아니고 Tailscale이 켜져 있으면 처음부터 외부 주소로 연결 */
    private fun startUrl(): String {
        val lan = prefs.getString("url", "") ?: ""
        val ts = prefs.getString("ts_url", "") ?: ""
        return if (ts.isNotEmpty() && Ts.vpnOn(this) && !Ts.onWifi(this)) ts else lan
    }

    override fun onResume() {
        super.onResume()
        if (remoteView != null) {
            if (waitVpn && Ts.vpnOn(this) && !(prefs.getString("url", "") ?: "").isEmpty()) {
                waitVpn = false
                closeRemoteHelper()
                Toast.makeText(this, "Tailscale 연결됨 — PC에 접속합니다", Toast.LENGTH_SHORT).show()
                web.loadUrl(startUrl())
            } else showRemoteHelper(null, keepMessage = true)
        }
    }

    private var remoteMsg: String? = null

    private fun closeRemoteHelper() {
        remoteView?.let { root.removeView(it) }
        remoteView = null
    }

    /** 매장 밖 접속(Tailscale) 도우미 화면 — 4단계 상태를 보여주고 버튼으로 바로 이동 */
    private fun showRemoteHelper(message: String?, keepMessage: Boolean = false) {
        if (!keepMessage) remoteMsg = message
        remoteView?.let { root.removeView(it) }
        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()
        val installed = Ts.installed(this)
        val vpn = Ts.vpnOn(this)
        val tsUrl = prefs.getString("ts_url", "") ?: ""
        val scroll = ScrollView(this).apply { setBackgroundColor(Color.parseColor("#F4F6F8")); isClickable = true }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(sidePad(20), px(24), sidePad(20), px(24)) }
        scroll.addView(box)
        remoteBox = box
        fun text(t: String, size: Float, color: String = "#10201C", bold: Boolean = false) = TextView(this).apply {
            text = t; textSize = size; setTextColor(Color.parseColor(color)); if (bold) typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, px(8))
        }
        box.addView(ImageView(this).apply { setImageResource(R.drawable.ic_fg_logo) }, LinearLayout.LayoutParams(px(72), px(72)))
        box.addView(text("매장 밖 접속 도우미", 22f, bold = true))
        box.addView(text("Tailscale(무료)을 켜 두면 매장 밖에서도 PC 비서에 연결됩니다. 아래 순서대로 하세요.", 15f, "#5A6C66"))
        remoteMsg?.let { box.addView(text(it, 15f, "#B3321F", true)) }
        fun step(n: Int, done: Boolean, title: String, desc: String, btn: String?, act: (() -> Unit)?) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; setPadding(px(14), px(12), px(14), px(12))
                setBackgroundColor(Color.parseColor(if (done) "#EEFAF1" else "#FFFFFF"))
            }
            card.addView(text("${if (done) "✔" else n.toString() + "."}  $title", 17f, if (done) "#0B7A33" else "#10201C", true))
            card.addView(text(desc, 14f, "#5A6C66"))
            if (btn != null && act != null) card.addView(Button(this).apply {
                text = btn; setBackgroundColor(Color.parseColor("#0E8F3A")); setTextColor(Color.WHITE)
                setOnClickListener { act() }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(48)))
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.topMargin = px(10); box.addView(card, lp)
        }
        step(1, installed, "Tailscale 앱 설치", if (installed) "설치되어 있습니다." else "Play 스토어에서 무료로 설치합니다.",
            if (installed) null else "설치하기") { Ts.install(this) }
        step(2, installed && vpn, "PC와 같은 계정으로 로그인", "Tailscale 앱에서 PC에 쓴 계정(Google·Microsoft 등)으로 로그인하세요.",
            if (installed) "Tailscale 열기" else null) { waitVpn = true; Ts.open(this) }
        step(3, vpn, "연결 켜기", if (vpn) "Tailscale이 켜져 있습니다." else "Tailscale 앱에서 연결 스위치를 켜세요. 켜고 돌아오면 자동으로 PC에 연결합니다.",
            if (installed && !vpn) "Tailscale 켜러 가기" else null) { waitVpn = true; Ts.open(this) }
        step(4, tsUrl.isNotEmpty(), "PC 외부 주소 받기",
            if (tsUrl.isNotEmpty()) "저장됨: ${Uri.parse(tsUrl).host}" else "PC 비서 [휴대폰] 버튼의 QR을 다시 찍으세요. (PC가 Tailscale에 연결된 뒤 만든 QR이어야 합니다)",
            "QR 다시 찍기") { scanQr() }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, px(16), 0, 0) }
        row.addView(Button(this).apply {
            text = "연결 시험"; setOnClickListener {
                if ((prefs.getString("url", "") ?: "").isEmpty()) { scanQr(); return@setOnClickListener }
                closeRemoteHelper(); triedAlt = false; web.loadUrl(startUrl())
            }
        }, LinearLayout.LayoutParams(0, px(52), 1f))
        row.addView(Button(this).apply { text = "닫기"; setOnClickListener { closeRemoteHelper() } }, LinearLayout.LayoutParams(0, px(52), 1f))
        box.addView(row)
        box.addView(text("현재: ${if (Ts.onWifi(this)) "와이파이" else "모바일 데이터"} · Tailscale ${if (vpn) "켜짐" else "꺼짐"}", 13f, "#5A6C66"))
        remoteView = scroll
        root.addView(scroll, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private fun openChooser(capture: Boolean, multiple: Boolean) {
        val dir = File(cacheDir, "photos").apply { mkdirs() }
        val photo = File(dir, "shot_${System.currentTimeMillis()}.jpg")
        cameraUri = FileProvider.getUriForFile(this, "$packageName.files", photo)
        val cam = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
            putExtra(MediaStore.EXTRA_OUTPUT, cameraUri)
            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        if (capture) { pickFiles.launch(cam); return }
        val gallery = Intent(Intent.ACTION_GET_CONTENT).apply {
            type = "image/*"
            addCategory(Intent.CATEGORY_OPENABLE)
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple)
        }
        val chooser = Intent.createChooser(gallery, "사진 선택").apply {
            putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(cam))
        }
        pickFiles.launch(chooser)
    }

    /** 첫 연결 화면: QR 스캔 또는 주소 직접 입력 */
    private fun showConnect(message: String?) {
        connectView?.let { root.removeView(it) }
        val dp = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#0E8F3A"))
            setPadding(sidePad(28), (28 * dp).toInt(), sidePad(28), (28 * dp).toInt())
            isClickable = true
        }
        connectBox = box
        fun tv(t: String, size: Float, color: String, bold: Boolean = false) = TextView(this).apply {
            text = t; textSize = size; setTextColor(Color.parseColor(color)); gravity = Gravity.CENTER
            if (bold) typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, (14 * dp).toInt())
        }
        box.addView(ImageView(this).apply { setImageResource(R.drawable.ic_fg_logo) },
            LinearLayout.LayoutParams((120 * dp).toInt(), (120 * dp).toInt()))
        box.addView(tv("MITORA AI 비서", 26f, "#FFFFFF", true))
        box.addView(tv(message ?: "PC의 비서 창에서 [휴대폰] 버튼을 누르고\n나오는 QR 코드를 찍어 주세요.", 16f, "#E8F8EE"))

        val scan = Button(this).apply {
            text = "QR 코드 찍기"; textSize = 18f
            setBackgroundColor(Color.parseColor("#E8F8EE")); setTextColor(Color.parseColor("#0E8F3A"))
            setOnClickListener { scanQr() }
        }
        box.addView(scan, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (56 * dp).toInt()))

        val input = EditText(this).apply {
            hint = "또는 주소 입력 (예: http://192.168.0.10:8765/?t=...)"
            setHintTextColor(Color.parseColor("#9FC2B5")); setTextColor(Color.WHITE); textSize = 14f
            setText(prefs.getString("url", "") ?: "")
        }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = (24 * dp).toInt()
        box.addView(input, lp)
        val go = Button(this).apply {
            text = "연결"; setOnClickListener { saveAndOpen(input.text.toString().trim()) }
        }
        box.addView(go, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (52 * dp).toInt()))
        if (!prefs.getString("url", "").isNullOrEmpty()) {
            val retry = Button(this).apply { text = "다시 시도"; setOnClickListener { saveAndOpen(prefs.getString("url", "")!!) } }
            box.addView(retry, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (52 * dp).toInt()))
        }
        val tsBtn = Button(this).apply {
            text = "매장 밖 접속 도우미 (Tailscale)"
            setOnClickListener { showRemoteHelper(null) }
        }
        val lp2 = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (52 * dp).toInt()); lp2.topMargin = (18 * dp).toInt()
        box.addView(tsBtn, lp2)
        // 플립 커버 화면처럼 작은 화면에서도 잘리지 않도록 스크롤 가능하게
        val sv = ScrollView(this).apply { isFillViewport = true; setBackgroundColor(Color.parseColor("#0E8F3A")); isClickable = true }
        sv.addView(box, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        connectView = sv
        root.addView(sv, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private fun scanQr() {
        val opts = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
        GmsBarcodeScanning.getClient(this, opts).startScan()
            .addOnSuccessListener { code -> saveAndOpen(code.rawValue ?: "") }
            .addOnFailureListener { Toast.makeText(this, "QR을 읽지 못했습니다: ${it.message}", Toast.LENGTH_LONG).show() }
    }

    private fun saveAndOpen(raw: String) {
        val uri = Uri.parse(raw)
        if ((uri.scheme ?: "") !in listOf("http", "https") || uri.host.isNullOrEmpty()) {
            Toast.makeText(this, "주소 형식이 올바르지 않습니다.", Toast.LENGTH_LONG).show(); return
        }
        val base = "${uri.scheme}://${uri.host}${if (uri.port > 0) ":${uri.port}" else ""}/"
        val ts = uri.getQueryParameter("ts")
        val tok = uri.getQueryParameter("t") ?: ""
        val ed = prefs.edit().putString("url", raw).putString("base", base)
        if (!ts.isNullOrEmpty()) {
            ed.putString("ts_url", "${uri.scheme}://$ts${if (uri.port > 0) ":${uri.port}" else ""}/?t=$tok")
              .putString("ts_base", "${uri.scheme}://$ts${if (uri.port > 0) ":${uri.port}" else ""}/")
        }
        ed.apply()
        connectView?.let { root.removeView(it) }
        connectView = null
        closeRemoteHelper()
        triedAlt = false
        web.loadUrl(startUrl())
    }
}
