package com.doubao.live

import android.annotation.SuppressLint
import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import coil.load
import com.doubao.live.databinding.ActivityPlayerBinding
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * 播放页：新站（西西直播）的直播流只允许在其官方播放器页面中播放，
 * 所以这里用 WebView 打开 {playerOrigin}/play/line/{信号id}，与网站本身的嵌入方式一致。
 */
class PlayerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_MATCH_ID = "matchId"

        fun start(ctx: Context, matchId: Int) {
            ctx.startActivity(Intent(ctx, PlayerActivity::class.java).putExtra(EXTRA_MATCH_ID, matchId))
        }
    }

    private lateinit var b: ActivityPlayerBinding
    private var matchId = 0
    private var lines: List<SignalLine> = emptyList()
    private var lineId = 0
    private var playerOrigin = ""
    private var fullscreen = false
    private var tv = false

    /** 网页播放器自己的全屏视图 */
    private var customView: View? = null
    private var customCallback: WebChromeClient.CustomViewCallback? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(b.root)

        tv = isTv()
        matchId = intent.getIntExtra(EXTRA_MATCH_ID, 0)
        b.web.keepScreenOn = true
        initWebView()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    customView != null -> customCallback?.onCustomViewHidden()
                    fullscreen && phoneForcedLandscape -> setFullscreen(false)
                    else -> finish()
                }
            }
        })

        loadDetail()

        // 电视 / 横屏设备直接全屏
        setFullscreen(tv || isLandscape())
        if (tv) {
            b.web.requestFocus()
            Toast.makeText(this, "遥控器 ↑↓ 切换信号，菜单键选择线路", Toast.LENGTH_LONG).show()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val id = intent.getIntExtra(EXTRA_MATCH_ID, 0)
        if (id != 0 && id != matchId) {
            matchId = id
            lineId = 0
            loadDetail()
        }
    }

    // ---------------- 播放器（WebView） ----------------

    @SuppressLint("SetJavaScriptEnabled")
    private fun initWebView() {
        with(b.web.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            loadWithOverviewMode = true
            useWideViewPort = true
            cacheMode = WebSettings.LOAD_DEFAULT
            // 保持 WebView 自带 UA：伪造的 UA 与浏览器实际版本不一致时，CDN 会拒绝请求（表现为 CORS 错误）
        }
        b.web.setBackgroundColor(0xFF000000.toInt())
        b.web.webViewClient = object : WebViewClient() {
            // 只允许停留在播放器域名内，页面里的广告等链接一律不跳转
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val host = request.url.host ?: return true
                return host != Uri.parse(playerOrigin).host
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (url.startsWith("http")) hideMessage()
            }
        }
        if (BuildConfig.DEBUG) WebView.setWebContentsDebuggingEnabled(true)
        b.web.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(msg: android.webkit.ConsoleMessage): Boolean {
                if (BuildConfig.DEBUG) android.util.Log.d("PlayerWeb", "${msg.messageLevel()} ${msg.message()} @${msg.sourceId()}:${msg.lineNumber()}")
                return true
            }

            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                customView = view
                customCallback = callback
                b.customView.addView(view, ViewGroup.LayoutParams(-1, -1))
                b.customView.visibility = View.VISIBLE
                if (!fullscreen) setFullscreen(true)
            }

            override fun onHideCustomView() {
                b.customView.removeAllViews()
                b.customView.visibility = View.GONE
                customView = null
                customCallback = null
                if (fullscreen && !tv && !isLandscapeDevice()) setFullscreen(false)
            }
        }
    }

    private fun playLine(id: Int, force: Boolean = false) {
        if (id == lineId && !force) return
        lineId = id
        syncChips()
        if (playerOrigin.isEmpty() || id == 0) return
        showMessage("正在加载直播…")
        b.web.loadUrl(Api.playerUrl(playerOrigin, id))
    }

    /** 遥控器上下键：切换到相邻线路 */
    private fun stepLine(delta: Int) {
        if (lines.size < 2) {
            Toast.makeText(this, "只有一个直播信号", Toast.LENGTH_SHORT).show()
            return
        }
        val i = lines.indexOfFirst { it.id == lineId }.coerceAtLeast(0)
        val next = lines[(i + delta + lines.size) % lines.size]
        Toast.makeText(this, "切换到：${next.name}", Toast.LENGTH_SHORT).show()
        playLine(next.id)
    }

    private fun showLinePicker() {
        if (lines.isEmpty()) return
        val names = lines.map { it.name }.toTypedArray()
        val current = lines.indexOfFirst { it.id == lineId }
        MaterialAlertDialogBuilder(this)
            .setTitle("选择直播信号")
            .setSingleChoiceItems(names, current) { d, which ->
                d.dismiss()
                playLine(lines[which].id, force = true)
            }
            .show()
    }

    private fun togglePlay() {
        b.web.evaluateJavascript(
            "(function(){var v=document.querySelector('video');if(v){v.paused?v.play():v.pause();}})()", null
        )
    }

    // ---------------- 遥控器按键 ----------------

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_CHANNEL_UP -> { stepLine(-1); return true }
                KeyEvent.KEYCODE_CHANNEL_DOWN -> { stepLine(1); return true }
                KeyEvent.KEYCODE_MENU -> { showLinePicker(); return true }
                KeyEvent.KEYCODE_DPAD_UP -> if (fullscreen) { stepLine(-1); return true }
                KeyEvent.KEYCODE_DPAD_DOWN -> if (fullscreen) { stepLine(1); return true }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ->
                    if (fullscreen || event.keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) { togglePlay(); return true }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    // ---------------- 比赛信息 & 线路 ----------------

    private fun loadDetail() {
        showMessage("正在获取直播信号…")
        lifecycleScope.launch {
            try {
                val page = Api.matchPage(matchId)
                val m = page.match
                playerOrigin = page.playerOrigin
                b.league.text = listOf(m.league, Times.format(m.matchTime, "MM-dd HH:mm"))
                    .filter { it.isNotBlank() }.joinToString("  ")
                b.home.text = m.home
                b.away.text = m.away
                b.score.text = if (m.homeScore != null) "${m.homeScore} : ${m.awayScore}" else "VS"
                b.homeLogo.load(m.homeLogo)
                b.awayLogo.load(m.awayLogo)
                b.state.text = when (m.status) {
                    1 -> m.progress.ifEmpty { "正在直播" }
                    2 -> "已完赛"
                    else -> "未开赛"
                }
                lines = page.lines
                buildChips()
                if (lines.isEmpty()) {
                    b.web.loadUrl("about:blank")
                    showMessage(if (m.status == 0) "比赛还未开始，暂无直播信号" else "暂无直播信号")
                } else {
                    playLine(lines.firstOrNull { it.id == lineId }?.id ?: lines.first().id, force = true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showMessage("加载失败：${e.message}")
            }
        }
    }

    private fun buildChips() {
        b.lines.removeAllViews()
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        lines.forEach { line ->
            val chip = Chip(this).apply {
                text = line.name
                tag = line.id
                isCheckable = true
                isCheckedIconVisible = false
                chipBackgroundColor = ColorStateList(states, intArrayOf(0xFFDFC79C.toInt(), 0xFF2A2D36.toInt()))
                setTextColor(ColorStateList(states, intArrayOf(0xFF1C1E25.toInt(), 0xFFDDDDDD.toInt())))
                chipStrokeWidth = 0f
                // 点击当前信号 = 重新加载
                setOnClickListener { playLine(line.id, force = true) }
            }
            b.lines.addView(chip)
        }
        syncChips()
    }

    private fun syncChips() {
        for (i in 0 until b.lines.childCount) {
            val chip = b.lines.getChildAt(i) as Chip
            chip.isChecked = chip.tag == lineId
        }
    }

    // ---------------- 全屏 / 画中画 ----------------

    /** 是否是手机竖屏时强制转成的横屏（区别于平板/盒子本身就是横屏） */
    private var phoneForcedLandscape = false

    private fun isLandscape() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    /** 设备本身处于横屏（不是我们强制转的） */
    private fun isLandscapeDevice() = isLandscape() && !phoneForcedLandscape

    private fun setFullscreen(on: Boolean) {
        fullscreen = on
        val ctl = WindowCompat.getInsetsController(window, window.decorView)
        val lp = b.playerBox.layoutParams as LinearLayout.LayoutParams
        if (on) {
            if (!tv && !isLandscape()) {
                phoneForcedLandscape = true
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
            b.info.visibility = View.GONE
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT
            ctl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            ctl.hide(WindowInsetsCompat.Type.systemBars())
            b.root.fitsSystemWindows = false
        } else {
            if (phoneForcedLandscape) {
                phoneForcedLandscape = false
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
            b.info.visibility = View.VISIBLE
            val dm = resources.displayMetrics
            lp.height = minOf(dm.widthPixels, dm.heightPixels) * 9 / 16
            ctl.show(WindowInsetsCompat.Type.systemBars())
            b.root.fitsSystemWindows = true
        }
        b.playerBox.layoutParams = lp
        b.root.requestApplyInsets()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (tv || phoneForcedLandscape) return
        // 平板等可自由旋转的设备：横屏自动全屏，转回竖屏退出全屏
        val landscape = newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (landscape != fullscreen) setFullscreen(landscape)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (!tv && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && lineId != 0) {
            enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build())
        }
    }

    override fun onPictureInPictureModeChanged(isInPip: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPip, newConfig)
        b.info.visibility = if (isInPip || fullscreen) View.GONE else View.VISIBLE
    }

    // ---------------- 生命周期 ----------------

    // 用 onStart/onStop 而不是 onResume/onPause：画中画时 Activity 处于 paused 但仍需继续播放
    override fun onStart() {
        super.onStart()
        b.web.onResume()
    }

    override fun onStop() {
        super.onStop()
        b.web.onPause()
    }

    override fun onDestroy() {
        b.web.loadUrl("about:blank")
        b.web.destroy()
        super.onDestroy()
    }

    private fun showMessage(msg: String) {
        b.message.text = msg
        b.message.visibility = View.VISIBLE
    }

    private fun hideMessage() {
        b.message.visibility = View.GONE
    }
}
