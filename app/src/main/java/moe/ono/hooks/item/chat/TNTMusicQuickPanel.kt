package moe.ono.hooks.item.chat

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import moe.ono.hooks.item.developer.TNTColors
import moe.ono.hooks.item.developer.TNTUi
import moe.ono.hooks.item.developer.dpOf
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/**
 * Lightweight music search and hand-off player. Search runs off the UI thread;
 * playback/viewing is delegated to the official music app or browser.
 */
internal object TNTMusicQuickPanel {
    private data class Song(
        val id: Long,
        val name: String,
        val artists: String,
        val album: String,
        val durationMs: Long
    )

    private val main = Handler(Looper.getMainLooper())
    private val requestId = AtomicInteger(0)
    private val cache = ConcurrentHashMap<String, Pair<Long, List<Song>>>()
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()

    fun show(context: Context) {
        val dialog = Dialog(context)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpOf(context, 18), dpOf(context, 18), dpOf(context, 18), dpOf(context, 16))
            background = TNTUi.rounded(context, TNTColors.paper, TNTColors.paperLine, 24)
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TNTUi.label(context, "TNT · 音乐快捷播放", 19f, TNTColors.ink, true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val close = Button(context).apply { text = "关闭"; TNTUi.styleButton(context, this) }
        header.addView(close)
        root.addView(header)
        root.addView(TNTUi.label(
            context,
            "搜索网易云音乐曲目，点「播放」即可在 TNT 面板内加载官方歌曲页。受版权、地区和账号权限限制的曲目仍由平台决定能否播放。",
            12f, TNTColors.textSecondary
        ).apply { setPadding(0, dpOf(context, 8), 0, dpOf(context, 12)) })

        val searchRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val query = TNTUi.searchField(context, "搜索歌名、歌手或关键词").apply {
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
        }
        val search = Button(context).apply {
            text = "搜索"
            TNTUi.styleButton(context, this, primary = true)
        }
        searchRow.addView(query, LinearLayout.LayoutParams(0, dpOf(context, 48), 1f).apply {
            marginEnd = dpOf(context, 8)
        })
        searchRow.addView(search)
        root.addView(searchRow)

        val quickLinks = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        fun quickLink(label: String, base: String) = Button(context).apply {
            text = label
            TNTUi.styleButton(context, this)
            setOnClickListener {
                val q = query.text.toString().trim()
                if (q.isBlank()) Toast.makeText(context, "先输入搜索内容", Toast.LENGTH_SHORT).show()
                else openUrl(context, base + Uri.encode(q))
            }
        }
        quickLinks.addView(quickLink("QQ音乐", "https://y.qq.com/n/ryqq/search?w="),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        quickLinks.addView(quickLink("B站音乐", "https://search.bilibili.com/all?keyword="),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(quickLinks)
        root.addView(TNTUi.spacer(context, 10))

        val status = TNTUi.label(context, "输入关键词开始搜索", 12f, TNTColors.textMuted)
        root.addView(status)
        val results = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(context).apply {
            isFillViewport = true
            addView(results)
        }
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        fun render(items: List<Song>) {
            results.removeAllViews()
            if (items.isEmpty()) {
                results.addView(TNTUi.emptyState(context, "没有找到歌曲", "换个关键词试试，或使用上方平台搜索入口。"))
                return
            }
            items.forEach { song ->
                val card = TNTUi.sectionCard(context, 12).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(TNTUi.label(context, song.name, 14f, TNTColors.ink, true))
                    val subtitle = buildString {
                        append(song.artists.ifBlank { "未知歌手" })
                        if (song.album.isNotBlank()) append(" · ").append(song.album)
                        if (song.durationMs > 0L) append(" · ").append(formatDuration(song.durationMs))
                    }
                    addView(TNTUi.label(context, subtitle, 11f, TNTColors.textMuted).apply {
                        setPadding(0, dpOf(context, 4), 0, dpOf(context, 8))
                    })
                    val actions = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                    val play = Button(context).apply {
                        text = "播放"
                        TNTUi.styleButton(context, this, primary = true)
                        setOnClickListener { openSong(context, song.id, song.name) }
                    }
                    val view = Button(context).apply {
                        text = "查看"
                        TNTUi.styleButton(context, this)
                        setOnClickListener { openSong(context, song.id, song.name) }
                    }
                    actions.addView(play, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    actions.addView(view, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = dpOf(context, 8)
                    })
                    addView(actions)
                }
                val params = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                params.bottomMargin = dpOf(context, 9)
                results.addView(card, params)
            }
        }

        fun doSearch() {
            val term = query.text.toString().trim()
            if (term.isBlank()) {
                Toast.makeText(context, "请输入歌名或歌手", Toast.LENGTH_SHORT).show()
                return
            }
            val current = requestId.incrementAndGet()
            status.text = "正在搜索…"
            search.isEnabled = false
            val cached = cache[term.lowercase()]
            if (cached != null && System.currentTimeMillis() - cached.first < 120_000L) {
                status.text = "搜索结果 · 缓存"
                render(cached.second)
                search.isEnabled = true
                return
            }
            Thread {
                val outcome = runCatching { searchSongs(term) }
                main.post {
                    if (current != requestId.get()) return@post
                    search.isEnabled = true
                    outcome.onSuccess { songs ->
                        cache[term.lowercase()] = System.currentTimeMillis() to songs
                        if (cache.size > 30) cache.keys.firstOrNull()?.let(cache::remove)
                        status.text = "找到 ${songs.size} 首歌曲"
                        render(songs)
                    }.onFailure {
                        status.text = "搜索失败"
                        results.removeAllViews()
                        results.addView(TNTUi.emptyState(context, "暂时无法搜索", it.message ?: "网络或平台暂不可用"))
                    }
                }
            }.start()
        }

        search.setOnClickListener { doSearch() }
        query.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) {
                doSearch()
                true
            } else false
        }

        root.addView(TNTUi.label(context, "提示：播放在 QQ 内打开官方网页播放器；不会提取受限音源或下载歌曲。", 11f, TNTColors.textMuted)
            .apply { setPadding(0, dpOf(context, 8), 0, 0) })
        close.setOnClickListener { dialog.dismiss() }
        dialog.setContentView(root)
        dialog.setOnShowListener {
            dialog.window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
                setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            }
        }
        dialog.show()
    }

    private fun searchSongs(query: String): List<Song> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val request = Request.Builder()
            .url("https://music.163.com/api/search/get/web?s=$encoded&type=1&limit=20&offset=0")
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36")
            .header("Referer", "https://music.163.com/")
            .build()
        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val root = runCatching { JSONObject(raw) }.getOrElse { throw IOException("搜索接口返回格式异常") }
            if (root.optInt("code", 200) != 200) throw IOException("音乐平台返回错误：${root.optInt("code")}")
            val songs = root.optJSONObject("result")?.optJSONArray("songs") ?: return emptyList()
            return (0 until songs.length()).mapNotNull { index ->
                val item = songs.optJSONObject(index) ?: return@mapNotNull null
                val id = item.optLong("id", 0L)
                val name = item.optString("name").trim()
                if (id <= 0L || name.isBlank()) return@mapNotNull null
                val artists = item.optJSONArray("artists")
                val artistNames = (0 until (artists?.length() ?: 0)).mapNotNull { artistIndex ->
                    artists?.optJSONObject(artistIndex)?.optString("name")?.takeIf { it.isNotBlank() }
                }.joinToString(" / ")
                val album = item.optJSONObject("album")?.optString("name").orEmpty()
                Song(id, name, artistNames, album, item.optLong("duration", 0L))
            }
        }
    }

    /**
     * Keep playback inside QQ/TNT by loading the platform's official song page in WebView.
     * No audio URL extraction, DRM bypass, or local downloading is performed.
     */
    private fun openSong(context: Context, id: Long, title: String) {
        val dialog = Dialog(context)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpOf(context, 12), dpOf(context, 10), dpOf(context, 12), dpOf(context, 10))
            background = TNTUi.rounded(context, TNTColors.paper, TNTColors.paperLine, 20)
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TNTUi.label(context, "正在播放 · $title", 15f, TNTColors.ink, true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val close = Button(context).apply {
            text = "关闭"
            TNTUi.styleButton(context, this)
            setOnClickListener { dialog.dismiss() }
        }
        header.addView(close)
        root.addView(header)
        val web = WebView(context)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            loadsImagesAutomatically = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            userAgentString = userAgentString + " TNTInQQMusic/1.0"
        }
        web.webViewClient = object : WebViewClient() {
            override fun onReceivedError(
                view: WebView?,
                request: android.webkit.WebResourceRequest?,
                error: android.webkit.WebResourceError?
            ) {
                if (request?.isForMainFrame == true) {
                    main.post {
                        Toast.makeText(context, "官方音乐页加载失败，可尝试外部打开", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        web.webChromeClient = WebChromeClient()
        root.addView(web, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        footer.addView(TNTUi.label(context, "由网易云官方页面提供播放，登录/版权/地区限制仍以平台为准。", 10f, TNTColors.textMuted),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val external = Button(context).apply {
            text = "外部打开"
            TNTUi.styleButton(context, this)
            setOnClickListener { openUrl(context, "https://music.163.com/song?id=$id") }
        }
        footer.addView(external)
        root.addView(footer)
        dialog.setContentView(root)
        dialog.setOnDismissListener {
            runCatching { web.stopLoading(); web.loadUrl("about:blank"); web.destroy() }
        }
        dialog.setOnShowListener {
            dialog.window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
                setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            }
        }
        dialog.show()
        web.loadUrl("https://music.163.com/#/song?id=$id")
    }

    private fun openUrl(context: Context, url: String) {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            Toast.makeText(context, "无法打开音乐平台：${it.javaClass.simpleName}", Toast.LENGTH_LONG).show()
        }
    }

    private fun formatDuration(durationMs: Long): String {
        val seconds = (durationMs / 1000L).coerceAtLeast(0L)
        return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
    }
}
