package com.toonshortcut.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * 다음 회차 확인 결과.
 * 실패와 "회차 번호가 없는 주소"를 나눈다. 전자는 다시 시도하면 되지만
 * 후자는 주소를 고쳐야 하므로 사용자가 할 일이 다르다.
 */
enum class NextStatus { UNKNOWN, YES, NO, FAILED, NO_EPISODE }

data class Comic(
    val id: String,
    var title: String,
    var path: String,
    var next: NextStatus = NextStatus.UNKNOWN,
    /** 확인이 실패했을 때의 이유. 원인을 짐작하지 않아도 되도록 그대로 남긴다. */
    var nextNote: String? = null,
    /**
     * 이 작품의 목록 페이지 주소. 비워두면 회차 주소에서 추측한다.
     * 추측이 빗나가는 작품만 직접 채워 넣으면 된다.
     */
    var listPath: String? = null,
    /** 목록 페이지에서 읽은 최신 회차. 몇 화 밀렸는지 보여주는 데 쓴다. */
    var latestEp: Int? = null,
    /**
     * 최신 회차의 실제 주소. 사이트가 준 것을 그대로 담는다.
     * 도중에 표기가 바뀌는 작품이 있어("074화" -> "EP.075_부제") 번호만
     * 갈아끼워서는 주소를 만들 수 없다.
     */
    var latestPath: String? = null,
    /**
     * 예비 사이트(예: 뉴토끼)에서 보던 페이지 경로. 사이트마다 주소 생김새가 달라서
     * 원래 사이트 주소와 따로 둔다. 도메인은 [Store.backupDomain] 하나를 같이 쓴다.
     */
    var backupPath: String? = null,
    /** 예비 사이트에서 보던 회차 표시("73화"). 페이지 제목에서 읽는다. */
    var backupLabel: String? = null,
)

/** 최근 본 기록 한 줄. 만화마다 마지막으로 연 페이지 하나만 남긴다. */
data class RecentEntry(
    val comicId: String,
    val title: String,
    /** 마지막으로 열었던 페이지 경로. 저장된 회차와 다를 수 있다(앞 회차를 다시 본 경우 등). */
    val path: String,
    /** "73화" 처럼 보여줄 회차. 모르면 null. */
    val label: String?,
    /** 예비 사이트에서 본 것인지 */
    val backup: Boolean,
    /** 마지막으로 본 시각 (밀리초) */
    val at: Long,
)

/**
 * 폰 안에만 저장한다. 서버도 DB도 쓰지 않는다.
 * 목록이 크지 않아 SharedPreferences + JSON 으로 충분하다.
 */
class Store(
    context: Context,
    /**
     * 정해진 목록만 쓸 때(1 또는 2). 아침 자동 확인은 앱 화면과 상관없이 늘 1번 목록을
     * 봐야 해서 둔다. null 이면 화면에서 고른 목록([activeList])을 따른다.
     */
    private val fixedList: Int? = null,
) {

    private val prefs = context.applicationContext.getSharedPreferences("toon", Context.MODE_PRIVATE)

    companion object {
        private const val KEY_DOMAIN = "domain"
        private const val KEY_COMICS = "comics"
        private const val KEY_COMICS_2 = "comics2"
        private const val KEY_BACKUP_DOMAIN = "backup_domain"
        private const val KEY_RECENT = "recent"
        private const val KEY_RECENT_2 = "recent2"
        private const val RECENT_MAX = 30

        private fun domainToJson(d: SiteUrl.Domain): JSONObject = JSONObject()
            .put("head", d.head)
            .put("prefix", d.prefix)
            .put("suffix", d.suffix)
            .put("pad", d.pad)
            .put("num", SiteUrl.clampNum(d.num))

        private fun domainFromJson(o: JSONObject): SiteUrl.Domain = SiteUrl.Domain(
            head = o.optString("head", ""),
            prefix = o.optString("prefix", "tkor"),
            suffix = o.optString("suffix", "com"),
            pad = o.optInt("pad", 3),
            num = SiteUrl.clampNum(o.optInt("num", 146)),
        )

        /**
         * 지금 보고 있는 목록 (1 또는 2).
         *
         * 일부러 저장하지 않는다. 앱을 다시 켜면 항상 1번으로 돌아와야
         * 숨긴 목록이 그대로 떠 있는 일이 없다. 화면끼리 값을 공유해야 하므로
         * 인스턴스가 아니라 여기에 둔다.
         */
        @Volatile
        var activeList: Int = 1

        fun toggleList(): Int {
            activeList = if (activeList == 1) 2 else 1
            return activeList
        }
    }

    private val comicsKey: String
        get() = if ((fixedList ?: activeList) == 1) KEY_COMICS else KEY_COMICS_2

    private object Keys {
        const val AUTO_SAVE = "auto_save_episode"
        const val MAIN_THEME = "main_theme"
        const val FEED_QUIET_OPEN = "feed_quiet_open"
        const val DAILY_ON = "daily_check_on"
        const val DAILY_HOUR = "daily_check_hour"
        const val DAILY_MIN = "daily_check_min"
        const val NOTIF_ASKED = "notif_permission_asked"
    }

    private val defaultDomain =
        SiteUrl.Domain(head = "", prefix = "tkor", suffix = "com", pad = 3, num = 146)

    var domain: SiteUrl.Domain
        get() {
            val raw = prefs.getString(KEY_DOMAIN, null) ?: return defaultDomain
            return try {
                val o = JSONObject(raw)
                SiteUrl.Domain(
                    head = o.optString("head", ""),
                    prefix = o.optString("prefix", "tkor"),
                    suffix = o.optString("suffix", "com"),
                    pad = o.optInt("pad", 3),
                    num = SiteUrl.clampNum(o.optInt("num", 146)),
                )
            } catch (e: Exception) {
                defaultDomain
            }
        }
        set(value) {
            val o = JSONObject()
                .put("head", value.head)
                .put("prefix", value.prefix)
                .put("suffix", value.suffix)
                .put("pad", value.pad)
                .put("num", SiteUrl.clampNum(value.num))
            prefs.edit().putString(KEY_DOMAIN, o.toString()).apply()
        }

    /** 최근 본 기록도 목록마다 따로 둔다. 숨긴 목록의 기록이 1번 목록에 보이면 안 된다. */
    private val recentKey: String
        get() = if ((fixedList ?: activeList) == 1) KEY_RECENT else KEY_RECENT_2

    /** 최근 본 순서. 맨 앞이 가장 최근. 지운 만화는 뺀다. */
    val recent: List<RecentEntry>
        get() {
            val raw = prefs.getString(recentKey, null) ?: return emptyList()
            val ids = comics.map { it.id }.toSet()
            return try {
                val arr = JSONArray(raw)
                (0 until arr.length()).mapNotNull { i ->
                    val o = arr.optJSONObject(i) ?: return@mapNotNull null
                    val id = o.optString("id", "")
                    val path = o.optString("path", "")
                    if (id !in ids || path.isEmpty()) return@mapNotNull null
                    RecentEntry(
                        comicId = id,
                        title = o.optString("title", ""),
                        path = path,
                        label = o.optString("label", "").ifEmpty { null },
                        backup = o.optBoolean("backup", false),
                        at = o.optLong("at", 0L),
                    )
                }
            } catch (e: Exception) {
                emptyList()
            }
        }

    /** 같은 만화의 예전 기록은 지우고 맨 앞에 넣는다. */
    fun recordRecent(e: RecentEntry) {
        val raw = prefs.getString(recentKey, null)
        val old = try {
            if (raw == null) JSONArray() else JSONArray(raw)
        } catch (x: Exception) {
            JSONArray()
        }
        val out = JSONArray()
        out.put(
            JSONObject().put("id", e.comicId).put("title", e.title).put("path", e.path)
                .put("label", e.label ?: "").put("backup", e.backup).put("at", e.at),
        )
        for (i in 0 until old.length()) {
            if (out.length() >= RECENT_MAX) break
            val o = old.optJSONObject(i) ?: continue
            if (o.optString("id") == e.comicId) continue
            out.put(o)
        }
        prefs.edit().putString(recentKey, out.toString()).apply()
    }

    /** 예비 사이트 도메인. 만화마다 예비 주소를 처음 넣을 때 정해진다. */
    var backupDomain: SiteUrl.Domain?
        get() {
            val raw = prefs.getString(KEY_BACKUP_DOMAIN, null) ?: return null
            return runCatching { domainFromJson(JSONObject(raw)) }.getOrNull()
        }
        set(value) {
            if (value == null) {
                prefs.edit().remove(KEY_BACKUP_DOMAIN).apply()
            } else {
                prefs.edit().putString(KEY_BACKUP_DOMAIN, domainToJson(value).toString()).apply()
            }
        }

    fun bumpBackupDomain(delta: Int): SiteUrl.Domain? {
        val d = backupDomain ?: return null
        val next = d.copy(num = SiteUrl.clampNum(d.num + delta))
        backupDomain = next
        return next
    }

    fun setBackupDomainNum(num: Int): SiteUrl.Domain? {
        val d = backupDomain ?: return null
        val next = d.copy(num = SiteUrl.clampNum(num))
        backupDomain = next
        return next
    }

    /** 예비 사이트 위치를 바꾼다. path 가 null 이면 지운다. */
    fun setBackup(id: String, path: String?, label: String?) {
        val list = comics
        val c = list.firstOrNull { it.id == id } ?: return
        c.backupPath = path?.ifEmpty { null }
        c.backupLabel = if (c.backupPath == null) null else label
        comics = list
    }

    var comics: MutableList<Comic>
        get() {
            val raw = prefs.getString(comicsKey, null) ?: return mutableListOf()
            return try {
                val arr = JSONArray(raw)
                val out = mutableListOf<Comic>()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val id = o.optString("id", "")
                    val path = o.optString("path", "")
                    if (id.isEmpty() || path.isEmpty()) continue
                    val next = runCatching {
                        NextStatus.valueOf(o.optString("next", NextStatus.UNKNOWN.name))
                    }.getOrDefault(NextStatus.UNKNOWN)
                    val note = o.optString("nextNote", "").ifEmpty { null }
                    val listPath = o.optString("listPath", "").ifEmpty { null }
                    val latestEp = if (o.has("latestEp") && !o.isNull("latestEp")) o.optInt("latestEp") else null
                    val latestPath = o.optString("latestPath", "").ifEmpty { null }
                    val backupPath = o.optString("backupPath", "").ifEmpty { null }
                    val backupLabel = o.optString("backupLabel", "").ifEmpty { null }
                    out.add(
                        Comic(
                            id, o.optString("title", "제목 없음"), path, next, note, listPath, latestEp, latestPath,
                            backupPath, backupLabel,
                        ),
                    )
                }
                out
            } catch (e: Exception) {
                mutableListOf()
            }
        }
        set(value) {
            val arr = JSONArray()
            for (c in value) {
                arr.put(
                    JSONObject().put("id", c.id).put("title", c.title).put("path", c.path)
                        .put("next", c.next.name)
                        .put("nextNote", c.nextNote ?: "")
                        .put("listPath", c.listPath ?: "")
                        .put("latestEp", c.latestEp ?: JSONObject.NULL)
                        .put("latestPath", c.latestPath ?: "")
                        .put("backupPath", c.backupPath ?: "")
                        .put("backupLabel", c.backupLabel ?: ""),
                )
            }
            prefs.edit().putString(comicsKey, arr.toString()).apply()
        }

    /** 회차 자동 저장 사용 여부. 끄면 상단 [저장] 버튼으로만 저장된다. */
    var autoSaveEpisode: Boolean
        get() = prefs.getBoolean(Keys.AUTO_SAVE, true)
        set(value) = prefs.edit().putBoolean(Keys.AUTO_SAVE, value).apply()

    /** 메인 화면 모양. MainScreen.THEMES 의 순서와 같다. */
    var mainTheme: Int
        get() = prefs.getInt(Keys.MAIN_THEME, 0)
        set(value) = prefs.edit().putInt(Keys.MAIN_THEME, value).apply()

    /** 매일 아침 자동 확인. 기본은 켜짐, 오전 9시. */
    var dailyOn: Boolean
        get() = prefs.getBoolean(Keys.DAILY_ON, true)
        set(value) = prefs.edit().putBoolean(Keys.DAILY_ON, value).apply()
    var dailyHour: Int
        get() = prefs.getInt(Keys.DAILY_HOUR, 9)
        set(value) = prefs.edit().putInt(Keys.DAILY_HOUR, value).apply()
    var dailyMinute: Int
        get() = prefs.getInt(Keys.DAILY_MIN, 0)
        set(value) = prefs.edit().putInt(Keys.DAILY_MIN, value).apply()

    /** 알림 권한을 한 번 물어봤는지. 거절한 사람에게 켤 때마다 다시 묻지 않으려고. */
    var notifAsked: Boolean
        get() = prefs.getBoolean(Keys.NOTIF_ASKED, false)
        set(value) = prefs.edit().putBoolean(Keys.NOTIF_ASKED, value).apply()

    /**
     * 새 회차 확인 결과 하나를 반영한다. 다음 화 버튼이 살아 있으면 새 회차,
     * 꺼져 있으면 최신. 결과가 없거나 버튼을 못 봤으면 실패.
     * 화면에서 누른 확인과 아침 자동 확인이 같은 기준을 쓰도록 여기 둔다.
     */
    fun applyCheck(id: String, o: WebEpisodeCheck.Outcome?) {
        when {
            o == null -> setNext(id, NextStatus.FAILED, "확인하지 못했습니다")
            o.error != null -> setNext(id, NextStatus.FAILED, o.error)
            o.hasNext == true -> setNext(id, NextStatus.YES, null, null, o.nextPath)
            o.hasNext == false -> setNext(id, NextStatus.NO)
            else -> setNext(id, NextStatus.FAILED, "다음 화 버튼을 찾지 못했습니다")
        }
    }

    /** 알림 피드 화면에서 "조용한 만화" 칸을 펼쳐 둘지. */
    var feedQuietOpen: Boolean
        get() = prefs.getBoolean(Keys.FEED_QUIET_OPEN, true)
        set(value) = prefs.edit().putBoolean(Keys.FEED_QUIET_OPEN, value).apply()

    fun bumpDomain(delta: Int): SiteUrl.Domain {
        val d = domain
        val next = d.copy(num = SiteUrl.clampNum(d.num + delta))
        domain = next
        return next
    }

    fun setDomainNum(num: Int): SiteUrl.Domain {
        val next = domain.copy(num = SiteUrl.clampNum(num))
        domain = next
        return next
    }

    fun addComic(title: String, path: String): Comic {
        val c = Comic(UUID.randomUUID().toString(), title, path)
        comics = comics.also { it.add(c) }
        return c
    }

    fun updateComic(
        id: String,
        title: String? = null,
        path: String? = null,
        listPath: String? = null,
    ) {
        val list = comics
        val c = list.firstOrNull { it.id == id } ?: return
        if (title != null) c.title = title
        if (listPath != null) c.listPath = listPath.ifEmpty { null }

        if (path != null && path != c.path) {
            // 작품이 아예 바뀌었는지 본다. 회차 번호 앞부분이 그 작품을 가리킨다.
            val oldSeries = SiteUrl.parseEpisode(c.path)?.before
            val newSeries = SiteUrl.parseEpisode(path)?.before

            c.path = path
            // 회차가 바뀌면 "다음 화가 있나"에 대한 이전 판정은 더 이상 맞지 않는다.
            c.next = NextStatus.UNKNOWN
            c.nextNote = null
            c.latestEp = null
            c.latestPath = null

            // 시즌이 넘어갔으면 예전 제목은 더 이상 맞지 않는다.
            // "사형집행관 1화"로 등록해두고 시즌2를 읽으면 제목만 옛것으로 남는다.
            //
            // 목록 주소는 건드리지 않는다. 이 사이트는 시즌이 갈려도 목록 페이지가
            // 하나다. 게다가 직접 넣어둔 주소를 지워버리면 되던 것까지 망가진다.
            // 제목을 직접 지정한 경우(title 인자)도 건드리지 않는다.
            if (title == null && oldSeries != null && newSeries != null &&
                oldSeries != newSeries && SiteUrl.relatedSeries(oldSeries, newSeries)
            ) {
                c.title = SiteUrl.guessTitle(path)
            }
        }
        comics = list
    }

    fun setNext(
        id: String,
        next: NextStatus,
        note: String? = null,
        latestEp: Int? = null,
        latestPath: String? = null,
    ) {
        val list = comics
        val c = list.firstOrNull { it.id == id } ?: return
        if (c.next == next && c.nextNote == note && c.latestEp == latestEp && c.latestPath == latestPath) return
        c.next = next
        c.nextNote = note
        c.latestEp = latestEp
        c.latestPath = latestPath
        comics = list
    }

    fun deleteComic(id: String) {
        comics = comics.filter { it.id != id }.toMutableList()
    }

    fun move(id: String, delta: Int) {
        val list = comics
        val i = list.indexOfFirst { it.id == id }
        if (i < 0) return
        val j = i + delta
        if (j < 0 || j >= list.size) return
        val tmp = list[i]
        list[i] = list[j]
        list[j] = tmp
        comics = list
    }

    /** 다른 폰으로 옮기거나 배우자와 목록을 나눌 때 쓴다. */
    fun exportJson(): String {
        val d = domain
        return JSONObject()
            .put("version", 1)
            .put(
                "domain",
                JSONObject().put("head", d.head).put("prefix", d.prefix)
                    .put("suffix", d.suffix).put("pad", d.pad).put("num", d.num),
            )
            .put("backupDomain", backupDomain?.let { domainToJson(it) } ?: JSONObject.NULL)
            .put(
                "comics",
                JSONArray().apply {
                    for (c in comics) {
                        put(
                            JSONObject().put("title", c.title).put("path", c.path)
                                .put("listPath", c.listPath ?: "")
                                .put("backupPath", c.backupPath ?: ""),
                        )
                    }
                },
            )
            .toString(2)
    }

    /** 기존 목록에 덧붙인다. 같은 경로는 건너뛴다. 돌려주는 값은 추가된 개수. */
    fun importJson(text: String): Int {
        val o = JSONObject(text)
        o.optJSONObject("domain")?.let { d ->
            domain = SiteUrl.Domain(
                head = d.optString("head", ""),
                prefix = d.optString("prefix", "tkor"),
                suffix = d.optString("suffix", "com"),
                pad = d.optInt("pad", 3),
                num = SiteUrl.clampNum(d.optInt("num", 146)),
            )
        }
        o.optJSONObject("backupDomain")?.let { backupDomain = domainFromJson(it) }
        val arr = o.optJSONArray("comics") ?: return 0
        val list = comics
        val seen = list.map { it.path }.toMutableSet()
        var added = 0
        for (i in 0 until arr.length()) {
            val c = arr.optJSONObject(i) ?: continue
            val path = c.optString("path", "")
            if (path.isEmpty() || !seen.add(path)) continue
            list.add(
                Comic(
                    id = UUID.randomUUID().toString(),
                    title = c.optString("title", SiteUrl.guessTitle(path)),
                    path = path,
                    listPath = c.optString("listPath", "").ifEmpty { null },
                    backupPath = c.optString("backupPath", "").ifEmpty { null },
                ),
            )
            added++
        }
        comics = list
        return added
    }
}
