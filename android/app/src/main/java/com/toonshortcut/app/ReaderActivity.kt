package com.toonshortcut.app

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 만화 사이트를 앱 안에서 직접 연다.
 *
 * 주소 번호는 앱이 스스로 바꾸지 않는다. 막혔을 때 다음 번호가 맞는지는 추측이고,
 * 틀리면 되돌리기가 번거롭기 때문이다. 회차는 실제로 그 페이지를 열었다는
 * 사실이라 추측이 아니므로 자동으로 저장한다.
 */
class ReaderActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_COMIC_ID = "comic_id"
        /** 목록에서 "새 회차 보기"로 들어올 때 건너뛸 회차 */
        const val EXTRA_EPISODE = "episode"
        /** 사이트가 알려준 주소로 바로 열 때. 번호만으로는 만들 수 없는 주소가 있다. */
        const val EXTRA_PATH = "path"
        /** 예비 사이트로 열 때. */
        const val EXTRA_BACKUP = "backup"
        /** 최근 본 기록에서 열 때. 마지막으로 보던 페이지를 그대로 연다(저장된 회차는 건드리지 않는다). */
        const val EXTRA_RESUME = "resume_path"

        /**
         * 페이지 안의 회차 주소를 모은다.
         *
         * a 태그만 보면 안 된다. 이 사이트는 회차를 onclick 이나 data- 속성에
         * 넣어두기도 해서, 문서 전체에서 따옴표 안의 .html 주소도 같이 긁는다.
         * 상대 주소는 a 요소에 넣었다 빼면 브라우저가 알아서 절대 주소로 만들어 준다.
         */
        private val JS_LINKS = """
            (function () {
              try {
                var seen = {}, out = [];
                function add(u) {
                  if (!u) return;
                  var a = document.createElement("a");
                  a.href = u;
                  var h = a.href;
                  if (h.indexOf(location.origin) !== 0) return;
                  if (seen[h]) return;
                  seen[h] = 1;
                  out.push(h);
                }
                var as = document.getElementsByTagName("a");
                for (var i = 0; i < as.length; i++) add(as[i].getAttribute("href"));
                var html = document.documentElement.outerHTML;
                var re = /["'(]([^"'()\s<>]*\.html?)["')]/gi, m;
                while ((m = re.exec(html)) !== null) add(m[1]);
                return JSON.stringify(out);
              } catch (e) {
                return "[]";
              }
            })()
        """.trimIndent()

        /**
         * 지금 페이지에 걸린 링크를 진단용으로 모은다.
         *
         * 목록 주소를 짐작하지 않고 사이트의 목록 버튼에서 읽어오려면, 그 버튼이
         * HTML 에서 어떻게 생겼는지부터 봐야 한다. 글자 없이 아이콘만 있을 수 있어서
         * 안쪽 HTML 과 감싼 요소까지 남긴다. 다른 사이트(광고) 링크는 개수만 센다.
         */
        /**
         * 사이트 아래쪽 바의 목록 버튼 주소를 읽는다. 없으면 빈 문자열.
         * 다른 사이트를 가리키거나 지금 페이지 자신을 가리키면 버린다.
         */
        private val JS_LIST_LINK = """
            (function () {
              try {
                var a = document.querySelector(${JSONObject.quote(SiteUrl.LIST_LINK_SELECTOR)});
                if (!a) return "";
                var u = new URL(a.getAttribute("href") || "", location.href);
                if (u.origin !== location.origin) return "";
                if (u.pathname === "/" || u.pathname === location.pathname) return "";
                return u.pathname + u.search;
              } catch (e) {
                return "";
              }
            })()
        """.trimIndent()

        /**
         * 사이트의 다음 화 버튼 상태. "last"(꺼짐), "next:/주소"(살아 있음),
         * "none"(버튼 없음) 중 하나. 새 회차 확인과 같은 기준이다.
         */
        private val JS_NEXT_STATE = """
            (function () {
              try {
                var a = document.querySelector(${JSONObject.quote(SiteUrl.NEXT_LINK_SELECTOR)});
                if (!a) return "none";
                var href = (a.getAttribute("href") || "").trim();
                var off = a.classList.contains("dis") || a.classList.contains("disabled") ||
                          href === "" || href === "#" || /^javascript:/i.test(href);
                if (off) return "last";
                var u = new URL(href, location.href);
                return "next:" + (u.origin === location.origin ? u.pathname + u.search : "");
              } catch (e) {
                return "none";
              }
            })()
        """.trimIndent()

        /**
         * 사이트의 "이전 화" 버튼이 가리키는 절대 주소. 꺼져 있거나 없으면 빈 문자열.
         * 지금 페이지가 저장된 회차의 바로 다음 화인지 알아볼 때 쓴다.
         */
        private val JS_PREV_HREF = """
            (function () {
              try {
                var a = document.querySelector(${JSONObject.quote(SiteUrl.PREV_LINK_SELECTOR)});
                if (!a) return "";
                var href = (a.getAttribute("href") || "").trim();
                if (href === "" || href === "#" || /^javascript:/i.test(href)) return "";
                return new URL(href, location.href).href;
              } catch (e) {
                return "";
              }
            })()
        """.trimIndent()

        private val JS_PAGE_DUMP = """
            (function () {
              try {
                function txt(el, n) { return (el.textContent || "").replace(/\s+/g, " ").trim().slice(0, n); }
                function cls(el) {
                  return (el && typeof el.className === "string") ? el.className.trim().slice(0, 60) : "";
                }
                function chain(el) {
                  var out = [], p = el.parentElement, k = 0;
                  while (p && k < 3) {
                    var s = p.tagName.toLowerCase();
                    if (p.id) s += "#" + p.id;
                    var c = cls(p);
                    if (c) s += "." + c.replace(/\s+/g, ".");
                    out.push(s);
                    p = p.parentElement;
                    k++;
                  }
                  return out.join(" < ");
                }
                var anchors = [], other = 0, seen = {};
                var as = document.getElementsByTagName("a");
                for (var i = 0; i < as.length; i++) {
                  var a = as[i];
                  var raw = a.getAttribute("href") || "";
                  var abs = a.href || raw;
                  if (/^https?:/i.test(abs) && abs.indexOf(location.origin) !== 0) { other++; continue; }
                  var key = abs + "|" + txt(a, 30);
                  if (seen[key]) continue;
                  seen[key] = 1;
                  if (anchors.length >= 250) continue;
                  anchors.push({
                    h: raw.slice(0, 300),
                    a: abs.slice(0, 300),
                    t: txt(a, 60),
                    c: cls(a),
                    i: a.id || "",
                    l: (a.getAttribute("title") || a.getAttribute("aria-label") || "").slice(0, 60),
                    k: a.innerHTML.replace(/\s+/g, " ").trim().slice(0, 120),
                    p: chain(a)
                  });
                }
                var clicks = [];
                var all = document.querySelectorAll("[onclick]");
                for (var j = 0; j < all.length && clicks.length < 50; j++) {
                  var e = all[j];
                  clicks.push({
                    g: e.tagName.toLowerCase(),
                    c: cls(e),
                    o: (e.getAttribute("onclick") || "").slice(0, 200),
                    t: txt(e, 40),
                    p: chain(e)
                  });
                }
                return JSON.stringify({
                  url: location.href, title: document.title,
                  anchors: anchors, clicks: clicks, other: other, total: as.length
                });
              } catch (err) {
                return JSON.stringify({ error: String(err) });
              }
            })()
        """.trimIndent()
    }

    private lateinit var store: Store
    private lateinit var web: WebView
    private lateinit var swipe: SwipeRefreshLayout
    private lateinit var titleView: TextView
    private lateinit var hostView: TextView
    private lateinit var progress: ProgressBar
    private lateinit var errorBar: LinearLayout
    private lateinit var errorText: TextView
    private lateinit var backupButton: TextView

    private var comicId: String = ""

    /**
     * 예비 사이트로 보고 있는지. 예비 사이트는 주소 생김새도 화면 구조도 달라서
     * 회차 자동 저장, 이웃 회차 찾기, 다음 화 판정을 하지 않는다.
     * 보던 위치는 페이지 제목에 만화 제목이 들어 있을 때만 저장한다.
     */
    private var backup = false

    /** 처음 한 번만 저장된 회차 대신 열 페이지. 최근 본 기록에서 들어왔을 때. */
    private var resumePath: String? = null

    /** 아래 바의 회차 넘기기 버튼. 다음 회차가 없으면 흐리게 둔다. */
    private lateinit var flipButton: TextView

    /** 지금 페이지에서 찾아낸 이웃 회차. (회차 번호, 주소) */
    private var nextLink: Pair<Int, String>? = null
    private var prevLink: Pair<Int, String>? = null

    private val comic: Comic?
        get() = store.comics.firstOrNull { it.id == comicId }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        comicId = intent.getStringExtra(EXTRA_COMIC_ID) ?: ""

        if (comic == null) {
            Toast.makeText(this, "만화를 찾을 수 없습니다.", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        // 목록에서 새 회차로 바로 들어온 경우 그 회차부터 연다.
        //
        // 사이트가 알려준 주소가 있으면 그것을 쓴다. 주소 끝에 해시가 붙는
        // 작품이 있어서("71화-22a5af") 회차 번호만으로는 주소를 만들 수 없다.
        // 번호로 만드는 쪽은 그런 주소가 없을 때의 대비책이다.
        backup = intent.getBooleanExtra(EXTRA_BACKUP, false) && store.backupDomain != null
        resumePath = intent.getStringExtra(EXTRA_RESUME)?.takeIf { it.startsWith("/") && it != "/" }
        val exactPath = intent.getStringExtra(EXTRA_PATH)
        val jumpTo = intent.getIntExtra(EXTRA_EPISODE, -1)
        if (!exactPath.isNullOrBlank()) {
            if (exactPath != comic?.path) store.updateComic(comicId, path = exactPath)
        } else if (jumpTo > 0) {
            val ref = comic?.let { SiteUrl.parseEpisode(it.path) }
            if (ref != null && ref.ep != jumpTo) {
                store.updateComic(comicId, path = SiteUrl.buildEpisodePath(ref, jumpTo))
            }
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
        }

        // 조작은 전부 아래에 둔다. 한 손으로 들었을 때 엄지가 닿는 곳이다.
        web = WebView(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setBackgroundColor(Color.WHITE)
        }
        swipe = SwipeRefreshLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            setColorSchemeColors(Ui.ACCENT)
            setProgressBackgroundColorSchemeColor(Ui.SURFACE)
            // 맨 위에서 아래로 당기면 새로고침. 브라우저와 같은 동작이다.
            setOnRefreshListener { load() }
            addView(web)
        }
        root.addView(swipe)

        root.addView(buildErrorBar())

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(2))
            progressTintList = android.content.res.ColorStateList.valueOf(Ui.ACCENT)
            visibility = View.GONE
        }
        root.addView(progress)

        root.addView(buildBottomBar())

        setContentView(root)
        root.padForSystemBars()

        configureWebView()
        refreshTitle()
        load()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (web.canGoBack()) web.goBack() else finish()
            }
        })
    }

    // ------------------------------------------------------------------ 상단 바

    private fun buildBottomBar(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Ui.SURFACE)
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }

        bar.addView(softButton("☰") { showMenu() })

        // 회차 넘기기. 사이트의 앞뒤 버튼은 페이지 한참 아래에 있어서
        // 한 손으로 잡고 볼 때 닿지 않는다. 왼쪽 끝에 붙여 엄지가 닿게 한다.
        // 눌러서 다음 화, 길게 눌러서 이전 화.
        flipButton = softButton("다음화") { goNeighbor(forward = true) }.apply {
            setOnLongClickListener {
                goNeighbor(forward = false)
                true
            }
        }
        bar.addWithGap(flipButton, dp(6))

        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = dp(10)
                rightMargin = dp(8)
            }
        }
        titleView = TextView(this).apply {
            textSize = 13f
            maxLines = 1
            setTypeface(null, Typeface.BOLD)
            setTextColor(Ui.TEXT)
        }
        hostView = TextView(this).apply {
            textSize = 10.5f
            maxLines = 1
            setTextColor(Ui.TEXT_FAINT)
        }
        texts.addView(titleView)
        texts.addView(hostView)
        bar.addView(texts)

        bar.addView(softButton("+1") { bumpDomain(1) })
        bar.addWithGap(accentButton("저장") { saveCurrent() }, dp(6))
        bar.addWithGap(softButton("목록") { finish() }, dp(6))
        return bar
    }

    private fun buildErrorBar(): View {
        errorBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.rounded(Ui.alpha(Ui.AMBER, 30), 0, context)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            visibility = View.GONE
        }
        errorText = TextView(this).apply {
            textSize = 12.5f
            setLineSpacing(dp(3).toFloat(), 1f)
            setTextColor(Ui.AMBER)
        }
        errorBar.addView(errorText)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) }
        }
        row.addView(softButton("주소 +1") { bumpDomain(1) })
        row.addWithGap(softButton("번호 입력") { askDomainNumber() }, dp(6))
        row.addWithGap(softButton("다시 시도") { load() }, dp(6))
        row.addWithGap(softButton("닫기") { errorBar.visibility = View.GONE }, dp(6))
        errorBar.addView(row)

        backupButton = accentButton("예비 사이트로 열기") { switchSite(true) }
        errorBar.addView(
            backupButton,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(8) },
        )
        return errorBar
    }

    private fun softButton(label: String, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            textSize = 12.5f
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setTextColor(Ui.TEXT)
            setPadding(dp(12), dp(9), dp(12), dp(9))
            Ui.tappable(this, Ui.rounded(Ui.SURFACE_HI, 12, context, Ui.BORDER))
            setOnClickListener { onClick() }
        }

    private fun accentButton(label: String, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            textSize = 12.5f
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setTextColor(Ui.ON_ACCENT)
            setPadding(dp(14), dp(9), dp(14), dp(9))
            Ui.tappable(this, Ui.rounded(Ui.ACCENT, 12, context))
            setOnClickListener { onClick() }
        }

    /**
     * 왼쪽 여백을 주며 붙인다.
     * addView(View, Int) 로 만들면 ViewGroup 의 "삽입 위치" 오버로드와 겹쳐
     * 멤버 함수가 우선 선택되므로 이름을 따로 둔다.
     */
    private fun LinearLayout.addWithGap(view: View, leftGap: Int) {
        addView(view, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { leftMargin = leftGap })
    }

    private fun showMenu() {
        val d = activeDomain()
        val auto = store.autoSaveEpisode
        val items = arrayOf(
            "새로고침",
            "주소 번호 내리기 (${d.num} → ${d.num - 1})",
            "주소 번호 직접 입력",
            if (auto) "회차 자동 저장 끄기 (지금 켜짐)" else "회차 자동 저장 켜기 (지금 꺼짐)",
            if (backup) "원래 사이트로 열기" else "예비 사이트로 열기",
            "브라우저로 열기",
            "이 페이지 진단 기록 복사",
        )
        AlertDialog.Builder(this)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> load()
                    1 -> bumpDomain(-1)
                    2 -> askDomainNumber()
                    3 -> {
                        store.autoSaveEpisode = !auto
                        toast(if (!auto) "회차를 자동으로 저장합니다." else "회차 자동 저장을 껐습니다.")
                        refreshTitle()
                    }
                    4 -> switchSite(!backup)
                    5 -> openInBrowser()
                    6 -> copyPageDiagnostics()
                }
            }
            .show()
    }

    /** 지금 보고 있는 쪽(원래 / 예비) 사이트의 도메인. */
    private fun activeDomain(): SiteUrl.Domain =
        if (backup) store.backupDomain ?: store.domain else store.domain

    /** 원래 사이트와 예비 사이트를 오간다. */
    private fun switchSite(toBackup: Boolean) {
        if (toBackup && store.backupDomain == null) {
            toast("예비 사이트 주소가 없습니다. 목록에서 만화를 길게 눌러 [수정]에서 넣어 주세요.")
            return
        }
        backup = toBackup
        setNeighbors(null, null)
        refreshTitle()
        if (toBackup && comic?.backupPath == null) {
            toast("이 만화의 예비 주소가 없어 예비 사이트 첫 화면을 엽니다. 찾아서 [저장]을 눌러 주세요.")
        }
        load()
    }

    private fun askDomainNumber() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(activeDomain().num.toString())
            setSelection(text.length)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(12), dp(24), 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle("주소 번호 직접 입력")
            .setView(box)
            .setPositiveButton("적용") { _, _ ->
                val n = input.text.toString().toIntOrNull() ?: return@setPositiveButton
                if (backup) store.setBackupDomainNum(n) else store.setDomainNum(n)
                errorBar.visibility = View.GONE
                refreshTitle()
                load()
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun openInBrowser() {
        val url = web.url ?: currentUrl()
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            toast("열 수 있는 브라우저가 없습니다.")
        }
    }

    // ------------------------------------------------------------------ 저장

    /** 지금 보고 있는 주소를 이 만화에 반영한다. 주소 번호와 회차를 한꺼번에 저장한다. */
    private fun saveCurrent() {
        if (backup) {
            saveBackupPosition(force = true)
            return
        }
        val url = web.url
        if (url == null) {
            toast("아직 페이지가 열리지 않았습니다.")
            return
        }
        val parsed = SiteUrl.parseInput(url)
        if (parsed == null) {
            toast("주소를 알아볼 수 없습니다.")
            return
        }

        val c = comic ?: return
        val old = SiteUrl.parseEpisode(c.path)
        val new = SiteUrl.parseEpisode(parsed.path)
        // autoSaveEpisode 와 같은 기준. 꼬리는 회차마다 달라지므로 견주지 않는다.
        val differentSeries = old != null && new != null && old.before != new.before

        if (differentSeries) {
            AlertDialog.Builder(this)
                .setTitle("다른 작품 같습니다")
                .setMessage("\"${c.title}\" 을(를) 지금 보고 있는 주소로 바꿀까요?\n\n${SiteUrl.decodeUri(parsed.path)}")
                .setPositiveButton("바꾸기") { _, _ -> commitSave(parsed) }
                .setNegativeButton("취소", null)
                .show()
            return
        }
        commitSave(parsed)
    }

    private fun commitSave(parsed: SiteUrl.Parsed) {
        val messages = mutableListOf<String>()

        parsed.domain?.let { d ->
            val cur = store.domain
            if (SiteUrl.sameShape(d, cur)) {
                if (d.num != cur.num) {
                    store.setDomainNum(d.num)
                    messages.add(SiteUrl.buildHost(store.domain))
                }
            } else {
                store.domain = d
                messages.add(SiteUrl.buildHost(d))
            }
        }

        val c = comic
        if (c != null && c.path != parsed.path) {
            store.updateComic(comicId, path = parsed.path)
            messages.add(SiteUrl.episodeLabel(parsed.path) ?: "주소")
        }

        errorBar.visibility = View.GONE
        refreshTitle()
        refreshNextFromPage()
        toast(if (messages.isEmpty()) "이미 저장된 주소입니다." else "저장: ${messages.joinToString(" · ")}")
    }

    /**
     * 같은 작품의 다른 회차로 넘어가면 알아서 저장한다.
     *
     * 회차 숫자 앞뒤 문자열이 똑같을 때만 같은 작품으로 본다.
     * 사이트 안에서 다른 작품으로 넘어가도 이 만화의 북마크를 덮어쓰지 않는다.
     */
    private fun autoSaveEpisode(url: String) {
        if (!store.autoSaveEpisode) return
        val c = comic ?: return
        val parsed = SiteUrl.parseInput(url) ?: return
        val old = SiteUrl.parseEpisode(c.path) ?: return
        val new = SiteUrl.parseEpisode(parsed.path) ?: return
        // 회차 번호 앞부분만 견준다. 뒷부분은 같은 작품이라도 회차마다 달라진다.
        // 부제가 붙기도 하고("209화 : 부제"), 사이트가 주소 끝에 해시를 붙이기도
        // 한다("71화-22a5af"). 뒷부분까지 같아야 한다고 하면 그런 회차를 전부
        // 다른 작품으로 보고 저장을 조용히 건너뛴다. 그러면 다 읽은 회차인데도
        // 목록에 "새 회차" 가 영영 남는다.
        if (old.before != new.before) return // 다른 작품
        if (old.ep == new.ep) return

        store.updateComic(comicId, path = parsed.path)
        toast("${new.ep}화 저장")
    }

    /**
     * 주소 모양이 달라도 사이트 버튼으로 이어지면 저장한다.
     *
     * 지금 페이지의 "이전 화" 버튼이 저장된 회차를 가리키면, 지금 페이지는 저장된
     * 회차의 바로 다음 화다. "소녀바둑_1부_40화" → "소녀바둑_2부_1화",
     * "…_121화" → "…_EP.122" 처럼 이름 짓는 방식이 바뀌어도 사이트가 직접 이어 둔
     * 링크라 틀리지 않는다. 주소로 같은 작품인지 따지는 [autoSaveEpisode] 가
     * 놓치는 경우를 메운다.
     */
    private fun followSiteChain() {
        if (!store.autoSaveEpisode) return
        val c = comic ?: return
        val viewing = web.url?.let { SiteUrl.parseInput(it) }?.path ?: return
        if (SiteUrl.decodeUri(viewing) == SiteUrl.decodeUri(c.path)) return

        web.evaluateJavascript(JS_PREV_HREF) { raw ->
            if (isFinishing || isDestroyed) return@evaluateJavascript
            val href = try {
                JSONTokener(raw ?: "").nextValue() as? String
            } catch (e: Exception) {
                null
            }
            if (href.isNullOrBlank()) return@evaluateJavascript
            val prev = SiteUrl.parseInput(href)?.path ?: return@evaluateJavascript
            val cur = comic ?: return@evaluateJavascript
            if (SiteUrl.decodeUri(prev) != SiteUrl.decodeUri(cur.path)) return@evaluateJavascript
            // 그사이 다른 페이지로 넘어갔으면 저장하지 않는다.
            val still = web.url?.let { SiteUrl.parseInput(it) }?.path
            if (still != viewing) return@evaluateJavascript

            store.updateComic(comicId, path = viewing)
            toast("${SiteUrl.episodeLabel(viewing) ?: "다음 화"} 저장")
            refreshTitle()
            refreshNextFromPage()
        }
    }

    /**
     * 지금 보는 페이지의 사이트 "다음 화" 버튼으로 목록의 표시를 갱신한다.
     * 새 회차 확인과 같은 기준이다. 버튼이 살아 있으면 새 회차, 꺼져 있으면 최신.
     *
     * 저장된 회차를 보고 있을 때만 판단한다. 다른 회차의 다음 버튼은 저장된
     * 회차와 상관이 없다. 버튼을 못 찾으면 기존 표시를 건드리지 않는다.
     */
    private fun refreshNextFromPage() {
        val c = comic ?: return
        val viewing = web.url?.let { SiteUrl.parseInput(it) }?.path ?: return
        if (SiteUrl.decodeUri(viewing) != SiteUrl.decodeUri(c.path)) return

        web.evaluateJavascript(JS_NEXT_STATE) { raw ->
            if (isFinishing || isDestroyed) return@evaluateJavascript
            val state = try {
                JSONTokener(raw ?: "").nextValue() as? String
            } catch (e: Exception) {
                null
            } ?: return@evaluateJavascript
            when {
                state == "last" -> store.setNext(comicId, NextStatus.NO)
                state.startsWith("next:") -> {
                    val path = state.removePrefix("next:").takeIf { it.startsWith("/") }
                    store.setNext(comicId, NextStatus.YES, null, null, path)
                }
                // "none": 버튼을 못 찾았다. 판단할 근거가 없으니 그대로 둔다.
            }
        }
    }

    // ------------------------------------------------------------------ 목록 주소

    /**
     * 사이트의 목록 버튼에서 이 만화의 목록 주소를 읽어 저장한다.
     *
     * 짐작해서 만든 목록 주소는 사이트가 이름 짓는 방식이 바뀔 때마다 빗나갔다.
     * 사이트가 직접 걸어둔 링크라 이쪽이 진짜다. 직접 넣어둔 값이 있어도 다르면
     * 이것으로 바꾼다.
     *
     * 다른 작품 페이지에 있으면 그 작품의 목록이므로 이 만화에 넣지 않는다.
     * 페이지가 다 열린 직후에 버튼이 아직 안 그려졌을 수 있어 한 번 더 본다.
     */
    private fun captureListLink(retry: Boolean = true) {
        // 다시 보기 전에 화면을 닫았으면 WebView 는 이미 정리됐다.
        if (isFinishing || isDestroyed) return
        val c = comic ?: return
        val viewing = web.url?.let { SiteUrl.parseInput(it) }?.path ?: return
        val viewingRef = SiteUrl.parseEpisode(viewing) ?: return
        val savedRef = SiteUrl.parseEpisode(c.path) ?: return
        if (viewingRef.before != savedRef.before) return

        web.evaluateJavascript(JS_LIST_LINK) { raw ->
            if (isFinishing || isDestroyed) return@evaluateJavascript
            val href = try {
                JSONTokener(raw ?: "").nextValue() as? String
            } catch (e: Exception) {
                null
            }
            val listPath = href?.let { SiteUrl.listPathFromHref(it) }
            if (listPath == null) {
                if (retry) web.postDelayed({ captureListLink(retry = false) }, 2000)
                return@evaluateJavascript
            }
            val cur = comic ?: return@evaluateJavascript
            if (cur.listPath == listPath) return@evaluateJavascript
            store.updateComic(comicId, listPath = listPath)
            toast("목록 주소 저장: ${SiteUrl.decodeUri(listPath)}")
        }
    }

    // ------------------------------------------------------------------ 회차 넘기기

    /**
     * 페이지 안에 있는 같은 작품의 회차 주소를 모아 바로 앞뒤 회차를 고른다.
     *
     * 회차 번호를 하나 올려서 주소를 만들면 안 된다. "209화 : 부제" 처럼 부제가
     * 붙는 작품은 다음 회차의 부제를 알 수 없어서 주소가 통째로 어긋난다.
     * 사이트가 실제로 걸어둔 주소를 쓰는 것만이 확실하다.
     *
     * 기준은 저장된 회차가 아니라 지금 열려 있는 회차다. 사이트 버튼으로 몇 화를
     * 넘긴 뒤에 눌러도 그 자리에서 이어진다.
     */
    private fun scanNeighbors() {
        val viewing = web.url?.let { SiteUrl.parseInput(it) }?.path
        val ref = viewing?.let { SiteUrl.parseEpisode(it) }
        if (ref == null) {
            setNeighbors(null, null)
            return
        }

        web.evaluateJavascript(JS_LINKS) { raw ->
            val urls = parseJsStringArray(raw)
            var next: Pair<Int, String>? = null
            var prev: Pair<Int, String>? = null

            for (url in urls) {
                val path = SiteUrl.parseInput(url)?.path ?: continue
                val ep = SiteUrl.parseEpisode(path) ?: continue
                // 회차 번호 앞부분이 같아야 같은 작품이다. 뒷부분은 부제라서
                // 회차마다 달라지므로 견주면 안 된다.
                if (ep.before != ref.before) continue
                if (ep.ep > ref.ep && (next == null || ep.ep < next!!.first)) next = ep.ep to url
                if (ep.ep < ref.ep && (prev == null || ep.ep > prev!!.first)) prev = ep.ep to url
            }
            setNeighbors(next, prev)
        }
    }

    private fun setNeighbors(next: Pair<Int, String>?, prev: Pair<Int, String>?) {
        nextLink = next
        prevLink = prev
        if (!::flipButton.isInitialized) return
        // 다음 회차가 없으면 눌러도 소용없다는 것을 보이게 한다.
        flipButton.alpha = if (next != null) 1f else 0.4f
        flipButton.text = if (next != null) "${next.first}화" else "다음화"
    }

    private fun goNeighbor(forward: Boolean) {
        if (backup) {
            toast("예비 사이트에서는 페이지 안의 다음 화 버튼을 써 주세요.")
            return
        }
        val link = if (forward) nextLink else prevLink
        if (link == null) {
            toast(
                if (forward) "다음 회차가 아직 없습니다."
                else "이전 회차를 찾지 못했습니다.",
            )
            return
        }
        setNeighbors(null, null)
        web.loadUrl(link.second)
    }

    /** evaluateJavascript 결과는 JSON 문자열 안에 든 JSON 이라 두 번 푼다. */
    private fun parseJsStringArray(raw: String?): List<String> {
        if (raw == null) return emptyList()
        return try {
            val inner = JSONTokener(raw).nextValue() as? String ?: return emptyList()
            val arr = JSONArray(inner)
            (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotEmpty() }
        } catch (e: Exception) {
            emptyList()
        }
    }

    // ------------------------------------------------------------------ 페이지 진단

    /**
     * 지금 보는 페이지에 걸린 링크를 모아 클립보드에 넣는다.
     *
     * 목록 주소를 회차 주소에서 짐작해 만들면 사이트가 이름 짓는 방식이 바뀔
     * 때마다 빗나간다(시즌2, 제, EP．, 1부 후기). 사이트 아래쪽의 목록 버튼에서
     * 진짜 주소를 읽어오는 쪽으로 바꾸려는데, 그 버튼의 생김새를 모르면 또
     * 짐작이 된다. 먼저 실제 모양을 받아본다.
     */
    private fun copyPageDiagnostics() {
        web.evaluateJavascript(JS_PAGE_DUMP) { raw ->
            val json = try {
                (JSONTokener(raw ?: "").nextValue() as? String)?.let { JSONObject(it) }
            } catch (e: Exception) {
                null
            }
            if (json == null) {
                toast("페이지를 읽지 못했습니다. 페이지가 다 열린 뒤 다시 해보세요.")
                return@evaluateJavascript
            }
            val text = buildPageDiagnostics(json)
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            if (cm == null) {
                toast("클립보드를 쓸 수 없습니다.")
                return@evaluateJavascript
            }
            cm.setPrimaryClip(ClipData.newPlainText("만화 바로가기 페이지 진단", text))
            toast("복사했습니다 (${text.length}자). 붙여넣기 하세요.")
        }
    }

    private fun buildPageDiagnostics(json: JSONObject): String {
        val c = comic
        val ref = c?.let { SiteUrl.parseEpisode(it.path) }
        // 링크 주소에 작품 이름이 들어 있는지 보려고 쓴다. 밑줄, 하이픈, 띄어쓰기
        // 어느 쪽으로 적혀 있어도 걸리게 세 가지를 다 만든다.
        val name = ref?.before?.substringAfterLast('/')?.trimEnd('_', '-', ' ', '.', '．').orEmpty()
        val nameForms = if (name.isEmpty()) emptyList() else {
            listOf(name, name.replace('_', '-'), name.replace('_', ' ')).distinct()
        }
        val version = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrNull() ?: "?"
        val now = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA).format(Date())
        val guessed = ref?.let { SiteUrl.guessListPath(it) }?.let { SiteUrl.decodeUri(it) }

        val text = buildString {
            appendLine("만화 바로가기 페이지 진단")
            appendLine("앱 버전: $version")
            appendLine("시각: $now")
            appendLine("현재 주소: ${SiteUrl.buildHost(store.domain)}")
            appendLine("만화: ${c?.title ?: "?"}")
            appendLine("저장된 회차: ${c?.path?.let { SiteUrl.decodeUri(it) } ?: "?"}")
            val savedList = c?.listPath?.let { SiteUrl.decodeUri(it) }
            appendLine("저장된 목록 주소: ${savedList ?: "(없음. 짐작하면 $guessed)"}")
            if (json.has("error")) {
                appendLine("페이지 읽기 오류: ${json.optString("error")}")
                return@buildString
            }
            appendLine("보는 페이지: ${SiteUrl.decodeUri(json.optString("url"))}")
            appendLine("페이지 제목: ${json.optString("title")}")
            val anchors = json.optJSONArray("anchors") ?: JSONArray()
            appendLine(
                "링크: 전체 ${json.optInt("total")}개 중 이 사이트 ${anchors.length()}개" +
                    " (다른 사이트 ${json.optInt("other")}개는 뺌)",
            )
            appendLine("=".repeat(50))
            appendLine()
            appendLine("[이 사이트 링크]")
            for (i in 0 until anchors.length()) {
                val a = anchors.optJSONObject(i) ?: continue
                val abs = a.optString("a")
                val path = if (abs.startsWith("http", ignoreCase = true)) SiteUrl.parseInput(abs)?.path else null
                val shown = path?.let { SiteUrl.decodeUri(it) } ?: abs
                val ep = path?.let { SiteUrl.parseEpisode(it) }
                val hasName = path != null && nameForms.any { shown.contains(it) }
                val tag = when {
                    ep != null && ref != null && ep.before == ref.before -> "회차 ${ep.ep} · 같은 작품"
                    ep != null -> "회차 ${ep.ep}"
                    hasName -> "★ 회차 없음 · 작품 이름 포함"
                    else -> "회차 없음"
                }
                appendLine("${i + 1}. [$tag] $shown")
                val rawHref = a.optString("h")
                if (rawHref.isNotEmpty() && !rawHref.startsWith("/") && !rawHref.startsWith("http", ignoreCase = true)) {
                    appendLine("    href: $rawHref")
                }
                val t = a.optString("t")
                if (t.isNotEmpty()) appendLine("    글자: $t")
                a.optString("l").takeIf { it.isNotEmpty() }?.let { appendLine("    설명: $it") }
                val cls = a.optString("c")
                val id = a.optString("i")
                if (cls.isNotEmpty() || id.isNotEmpty()) appendLine("    class=$cls id=$id")
                a.optString("k").takeIf { it.isNotEmpty() && it != t }?.let { appendLine("    안: $it") }
                a.optString("p").takeIf { it.isNotEmpty() }?.let { appendLine("    위치: $it") }
            }
            val clicks = json.optJSONArray("clicks") ?: JSONArray()
            if (clicks.length() > 0) {
                appendLine()
                appendLine("[onclick 이 걸린 요소]")
                for (i in 0 until clicks.length()) {
                    val e = clicks.optJSONObject(i) ?: continue
                    appendLine("${i + 1}. <${e.optString("g")}> ${e.optString("o")}")
                    e.optString("t").takeIf { it.isNotEmpty() }?.let { appendLine("    글자: $it") }
                    e.optString("c").takeIf { it.isNotEmpty() }?.let { appendLine("    class=$it") }
                    e.optString("p").takeIf { it.isNotEmpty() }?.let { appendLine("    위치: $it") }
                }
            }
        }
        // 링크가 아주 많은 페이지도 있어서 붙여넣을 수 있는 크기로 자른다.
        return if (text.length > 80_000) text.take(80_000) + "\n…(잘림)" else text
    }

    // ------------------------------------------------------------------ WebView

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView() {
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true
            displayZoomControls = false
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        }

        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progress.progress = newProgress
                progress.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
            }
        }

        web.webViewClient = object : WebViewClient() {

            /**
             * 만화 사이트 밖으로 나가는 이동을 막는다.
             *
             * 이 화면에는 주소창이 없어서 광고가 다른 사이트로 넘기면 그 페이지가
             * 앱 화면처럼 보인다. 그래서 같은 모양의 주소(번호만 다른 것 포함)만
             * 앱 안에서 열고, 나머지는 막는다. 사용자가 직접 누른 것이면 브라우저로
             * 열지 물어본다. 브라우저에는 주소창이 있어서 어디인지 보인다.
             */
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val req = request ?: return false
                if (!req.isForMainFrame) return false
                val uri = req.url ?: return true
                val scheme = uri.scheme?.lowercase()
                // intent:, market: 같은 건 원래도 열리지 않았다. 앱을 띄우지 않고 막는다.
                if (scheme != "http" && scheme != "https") return true
                if (isSiteHost(uri.host)) return false

                if (req.hasGesture()) {
                    askOpenOutside(uri)
                } else {
                    toast("광고로 보이는 다른 사이트 이동을 막았습니다.")
                }
                return true
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                if (backup) {
                    refreshTitle()
                    setNeighbors(null, null)
                    return
                }
                if (url != null) autoSaveEpisode(url)
                refreshTitle()
                // 페이지가 바뀌면 이전 페이지에서 찾아둔 주소는 버린다.
                // 남겨두면 엉뚱한 회차로 건너뛴다.
                setNeighbors(null, null)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                swipe.isRefreshing = false
                recordRecent()
                if (backup) {
                    // 제목이 바뀐 뒤라야 어느 만화 페이지인지 알 수 있어서 여기서만 저장한다.
                    saveBackupPosition()
                    refreshTitle()
                    return
                }
                if (url != null) autoSaveEpisode(url)
                followSiteChain()
                refreshTitle()
                refreshNextFromPage()
                scanNeighbors()
                captureListLink()
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?,
            ) {
                super.onReceivedError(view, request, error)
                // 이미지 같은 부수 요청 실패는 무시한다.
                if (request?.isForMainFrame != true) return
                swipe.isRefreshing = false
                showError()
            }
        }
    }

    /** 저장된 도메인과 같은 모양(번호만 다를 수 있음)이거나 지금 보는 페이지와 같은 호스트인지. */
    private fun isSiteHost(host: String?): Boolean {
        val h = host?.lowercase()?.removePrefix("www.") ?: return false
        if (h.isEmpty()) return false
        if (h == SiteUrl.buildHost(store.domain).lowercase().removePrefix("www.")) return true
        val current = web.url?.let { runCatching { Uri.parse(it).host }.getOrNull() }
            ?.lowercase()?.removePrefix("www.")
        if (current != null && h == current) return true
        val parsed = SiteUrl.parseHost(h) ?: return false
        for (d in listOfNotNull(store.domain, store.backupDomain)) {
            val mine = SiteUrl.parseHost(SiteUrl.buildHost(d).lowercase().removePrefix("www.")) ?: continue
            if (SiteUrl.sameShape(parsed, mine)) return true
        }
        return false
    }

    // ------------------------------------------------------------------ 예비 사이트

    /**
     * 예비 사이트에서 보던 위치를 저장한다.
     *
     * 예비 사이트 주소에는 작품 이름이 없어서(예: /webtoon/69106589/…) 주소로는
     * 같은 작품인지 알 수 없다. 페이지 제목에 만화 제목이 들어 있을 때만 저장한다.
     * [저장] 단추로 부르면(force) 제목을 따지지 않고 지금 페이지를 저장한다.
     */
    private fun saveBackupPosition(force: Boolean = false) {
        val c = comic ?: return
        val url = web.url ?: return
        val parsed = SiteUrl.parseInput(url) ?: return
        if (parsed.path.isBlank() || parsed.path == "/") {
            if (force) toast("만화 회차 페이지에서 눌러 주세요.")
            return
        }
        val pageTitle = web.title.orEmpty()
        if (!force) {
            if (!store.autoSaveEpisode) return
            if (!titleMatches(c.title, pageTitle)) return
        }

        // 예비 사이트도 번호가 바뀌면 따라간다.
        parsed.domain?.let { d ->
            val cur = store.backupDomain
            if (cur == null || !SiteUrl.sameShape(d, cur) || d.num != cur.num) store.backupDomain = d
        }
        if (parsed.path == c.backupPath) {
            if (force) toast("이미 저장된 주소입니다.")
            return
        }
        val label = Regex("""(\d+)\s*화""").find(pageTitle)?.let { "${it.groupValues[1]}화" }
        store.setBackup(comicId, parsed.path, label)
        toast("예비 사이트 ${label ?: "이 페이지"} 저장")
        refreshTitle()
    }

    /** 띄어쓰기·기호를 빼고 견준다. "망나니-소교주로-환생했다" ↔ "망나니 소교주로 환생했다 45화" */
    private fun titleMatches(comicTitle: String, pageTitle: String): Boolean {
        fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
        val page = norm(pageTitle)
        val t = norm(comicTitle)
        if (t.isEmpty() || page.isEmpty()) return false
        if (page.contains(t)) return true
        // "사형집행관 시즌2" 처럼 시즌 표시는 사이트마다 달라서 떼고 한 번 더 본다.
        val core = t.replace(Regex("(시즌\\d+|season\\d+|\\d+부)$"), "")
        return core.length >= 2 && core != t && page.contains(core)
    }

    private var outsideDialog: AlertDialog? = null

    private fun askOpenOutside(uri: Uri) {
        if (isFinishing || isDestroyed) return
        if (outsideDialog?.isShowing == true) return
        outsideDialog = AlertDialog.Builder(this)
            .setTitle("다른 사이트로 가려고 합니다")
            .setMessage("${uri.host}\n\n광고일 수 있어 앱 안에서는 열지 않았습니다.")
            .setPositiveButton("막기", null)
            .setNeutralButton("브라우저로 열기") { _, _ ->
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                } catch (e: Exception) {
                    toast("열 수 있는 브라우저가 없습니다.")
                }
            }
            .show()
    }

    /** 번호를 대신 바꾸지 않는다. 무엇을 할지는 사용자가 고른다. */
    private fun showError() {
        errorText.text =
            "${SiteUrl.buildHost(activeDomain())} 를 못 불러왔습니다.\n주소가 막혔다면 번호를 올려 보세요."
        // 원래 사이트가 막혔을 때만 예비 사이트를 권한다.
        backupButton.visibility = if (!backup && store.backupDomain != null) View.VISIBLE else View.GONE
        errorBar.visibility = View.VISIBLE
    }

    private fun currentUrl(): String {
        val d = activeDomain()
        val c = comic ?: return "https://" + SiteUrl.buildHost(d) + "/"
        if (backup) return SiteUrl.buildUrl(d, c.backupPath ?: "/")
        return SiteUrl.buildUrl(d, c.path)
    }

    private fun load() {
        errorBar.visibility = View.GONE
        val resume = resumePath
        resumePath = null
        web.loadUrl(if (resume != null) SiteUrl.buildUrl(activeDomain(), resume) else currentUrl())
    }

    /**
     * 최근 본 기록에 남긴다. 앱을 끄고 나서 "마지막에 뭘 보고 있었지" 를 찾을 수 있게
     * 회차 페이지를 열 때마다 만화별로 마지막 페이지를 덮어쓴다.
     */
    private fun recordRecent() {
        val c = comic ?: return
        val path = web.url?.let { SiteUrl.parseInput(it) }?.path ?: return
        if (path.isBlank() || path == "/") return
        val label = if (backup) {
            // 예비 사이트는 주소에 작품 이름이 없어 다른 작품 페이지까지 남기지 않게 제목을 본다.
            if (!titleMatches(c.title, web.title.orEmpty())) return
            Regex("""(\d+)\s*화""").find(web.title.orEmpty())?.let { "${it.groupValues[1]}화" }
        } else {
            // 원래 사이트에서는 회차 페이지만 남긴다. 목록·게시판 같은 곳은 빼고.
            SiteUrl.parseEpisode(path) ?: return
            SiteUrl.episodeLabel(path)
        }
        store.recordRecent(
            RecentEntry(c.id, c.title, path, label, backup, System.currentTimeMillis()),
        )
    }

    private fun bumpDomain(delta: Int) {
        val d = if (backup) {
            store.bumpBackupDomain(delta) ?: return
        } else {
            store.bumpDomain(delta)
        }
        refreshTitle()
        toast("${SiteUrl.buildHost(d)} 로 이동합니다.")
        load()
    }

    /** 제목에는 저장된 회차를, 아래 줄에는 지금 보고 있는 주소를 보여준다. */
    private fun refreshTitle() {
        if (backup) {
            val c = comic
            val label = c?.backupLabel
            titleView.text = (c?.title ?: "만화") + if (label != null) " · $label" else ""
            titleView.setTextColor(Ui.TEXT)
            val host = web.url?.let { runCatching { Uri.parse(it).host }.getOrNull() }
                ?: SiteUrl.buildHost(activeDomain())
            hostView.text = "$host · 예비 사이트"
            hostView.setTextColor(Ui.AMBER)
            return
        }
        val c = comic
        val saved = c?.let { SiteUrl.episodeLabel(it.path) }
        val name = c?.title ?: "만화"

        val viewing = web.url?.let { SiteUrl.parseInput(it) }
        val viewingLabel = viewing?.let { SiteUrl.episodeLabel(it.path) }
        val host = viewing?.domain?.let { SiteUrl.buildHost(it) } ?: SiteUrl.buildHost(store.domain)

        val unsaved = viewingLabel != null && saved != null && viewingLabel != saved

        titleView.text = if (saved != null) "$name · $saved" else name
        titleView.setTextColor(if (unsaved) Ui.AMBER else Ui.TEXT)
        hostView.text = if (unsaved) "$host · 보는 중 $viewingLabel (저장 안 됨)" else host
        hostView.setTextColor(if (unsaved) Ui.AMBER else Ui.TEXT_FAINT)
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun dp(v: Int): Int = Ui.dp(this, v)

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }
}
