package com.toonshortcut.app

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.webkit.WebView
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.util.Calendar

/**
 * 매일 정해진 시각(기본 오전 9시)에 새 회차를 확인하고 결과를 알림으로 띄운다.
 *
 * 흐름: 정확한 알람 → [DailyCheckReceiver] → 포그라운드 서비스 [DailyCheckService]
 * → 화면에서 누르는 것과 같은 [WebEpisodeCheck] → 결과 저장 → 알림.
 *
 * 확인은 화면과 마찬가지로 WebView 안에서 한다. 앱에서 직접 요청하면 통신사가
 * 연결을 끊기 때문이다. 늘 1번 목록만 본다. 숨긴 목록의 제목이 알림에 뜨면 안 된다.
 */
object DailyCheck {

    const val ACTION_ALARM = "com.toonshortcut.app.DAILY_CHECK"
    private const val CHANNEL_RESULT = "daily_result"
    private const val CHANNEL_WORK = "daily_work"
    const val NOTIF_RESULT = 901
    const val NOTIF_WORK = 902

    /** 다음 알람을 건다. 꺼져 있으면 지운다. 앱을 켤 때, 설정을 바꿀 때, 재부팅 후에 부른다. */
    fun schedule(ctx: Context) {
        val store = Store(ctx, fixedList = 1)
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = alarmIntent(ctx)
        am.cancel(pi)
        if (!store.dailyOn) return

        val at = nextTime(store.dailyHour, store.dailyMinute)
        val exactOk = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
        try {
            if (exactOk) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            }
        } catch (e: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }

    /** 오늘 그 시각이 지났으면 내일. */
    fun nextTime(hour: Int, minute: Int, now: Long = System.currentTimeMillis()): Long {
        val c = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (c.timeInMillis <= now + 30_000L) c.add(Calendar.DAY_OF_YEAR, 1)
        return c.timeInMillis
    }

    private fun alarmIntent(ctx: Context): PendingIntent =
        PendingIntent.getBroadcast(
            ctx,
            1,
            Intent(ctx, DailyCheckReceiver::class.java).setAction(ACTION_ALARM),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    fun ensureChannels(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_RESULT, "새 회차 알림", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "매일 아침 새 회차 확인 결과"
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_WORK, "확인 중 표시", NotificationManager.IMPORTANCE_MIN).apply {
                description = "아침 자동 확인이 도는 동안 잠깐 보이는 알림"
                setShowBadge(false)
            },
        )
    }

    fun canNotify(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    /** 알림을 누르면 앱 첫 화면. autoCheck 면 열자마자 새 회차 확인을 돌린다. */
    private fun openApp(ctx: Context, autoCheck: Boolean): PendingIntent =
        PendingIntent.getActivity(
            ctx,
            if (autoCheck) 3 else 2,
            Intent(ctx, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(MainActivity.EXTRA_AUTO_CHECK, autoCheck),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    fun workNotification(ctx: Context) =
        NotificationCompat.Builder(ctx, CHANNEL_WORK)
            .setSmallIcon(R.drawable.ic_refresh)
            .setContentTitle("새 회차 확인 중…")
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setOngoing(true)
            .setSilent(true)
            .build()

    /** 결과 알림. 새 회차가 있으면 제목들을, 없으면 조용히 "없음" 을 띄운다. */
    fun postResult(ctx: Context, title: String, body: String, loud: Boolean, autoCheckOnTap: Boolean = false) {
        if (!canNotify(ctx)) return
        ensureChannels(ctx)
        val n = NotificationCompat.Builder(ctx, CHANNEL_RESULT)
            .setSmallIcon(R.drawable.ic_bell)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(openApp(ctx, autoCheckOnTap))
            .setAutoCancel(true)
            .setSilent(!loud)
            .setPriority(if (loud) NotificationCompat.PRIORITY_DEFAULT else NotificationCompat.PRIORITY_LOW)
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify(NOTIF_RESULT, n)
        } catch (e: SecurityException) {
            // 그사이 권한을 끈 경우. 할 수 있는 게 없다.
        }
    }

    /** 백그라운드 확인을 시작하지 못했을 때. 누르면 앱이 열리면서 바로 확인한다. */
    fun postTapToCheck(ctx: Context) =
        postResult(ctx, "새 회차 확인", "자동으로 확인하지 못했습니다. 눌러서 확인하세요.", loud = true, autoCheckOnTap = true)
}

/** 알람과 재부팅을 받는다. */
class DailyCheckReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            DailyCheck.ACTION_ALARM -> {
                // 내일 것부터 다시 건다. 정확한 알람은 한 번만 울린다.
                DailyCheck.schedule(context)
                try {
                    ContextCompat.startForegroundService(context, Intent(context, DailyCheckService::class.java))
                } catch (e: Exception) {
                    // 안드로이드가 백그라운드에서 서비스를 못 띄우게 막은 경우.
                    DailyCheck.postTapToCheck(context)
                }
            }
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> DailyCheck.schedule(context)
        }
    }
}

/**
 * 확인하는 동안만 떠 있는 서비스. WebView 를 하나 만들어 화면과 같은 확인을 돌리고,
 * 끝나면 결과를 저장하고 알림을 띄운 뒤 스스로 내려간다.
 */
class DailyCheckService : Service() {

    private var web: WebView? = null
    private var running = false
    private val main = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        DailyCheck.ensureChannels(this)
        try {
            ServiceCompat.startForeground(
                this,
                DailyCheck.NOTIF_WORK,
                DailyCheck.workNotification(this),
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
            )
        } catch (e: Exception) {
            DailyCheck.postTapToCheck(this)
            stopSelf()
            return START_NOT_STICKY
        }
        if (running) return START_NOT_STICKY
        running = true

        val store = Store(this, fixedList = 1)
        val comics = store.comics
        if (comics.isEmpty()) {
            finish()
            return START_NOT_STICKY
        }

        val w = WebView(this)
        web = w
        // 무슨 일이 있어도 이 시간이 지나면 내려간다. WebEpisodeCheck 자체 제한(최대 4분)보다 길게.
        main.postDelayed({ if (running) finish() }, 6 * 60_000L)

        WebEpisodeCheck(w, store.domain).start(
            comics,
            onProgress = { _, _ -> },
            onDone = { outcomes, _ ->
                val byId = outcomes.associateBy { it.comicId }
                for (c in comics) store.applyCheck(c.id, byId[c.id])
                notifyResult(store, outcomes.isEmpty())
                finish()
            },
        )
        return START_NOT_STICKY
    }

    private fun notifyResult(store: Store, nothingChecked: Boolean) {
        val list = store.comics
        val fresh = list.filter { it.next == NextStatus.YES }
        val failed = list.count { it.next == NextStatus.FAILED || it.next == NextStatus.NO_EPISODE }
        when {
            nothingChecked -> DailyCheck.postResult(
                this,
                "새 회차 확인 실패",
                "${SiteUrl.buildHost(store.domain)} 에 접속하지 못했습니다. 주소 번호를 확인해 주세요.",
                loud = true,
            )
            fresh.isNotEmpty() -> {
                val lines = fresh.joinToString("\n") { c ->
                    val next = c.latestPath?.let { SiteUrl.episodeLabel(it) }
                    "• " + c.title + (next?.let { " $it" } ?: "")
                }
                DailyCheck.postResult(
                    this,
                    "새 회차 ${fresh.size}편",
                    lines + if (failed > 0) "\n(확인 실패 ${failed}편)" else "",
                    loud = true,
                )
            }
            else -> DailyCheck.postResult(
                this,
                "새 회차 없음",
                "${list.size}편 모두 최신입니다." + if (failed > 0) " (확인 실패 ${failed}편)" else "",
                loud = false,
            )
        }
    }

    private fun finish() {
        running = false
        main.removeCallbacksAndMessages(null)
        web?.destroy()
        web = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        web?.destroy()
        web = null
        super.onDestroy()
    }
}
