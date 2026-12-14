package com.example.thaisub

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.sqrt

/**
 * 다른 앱에서 재생되는 소리를 받아서 몇 초 단위로 자르고,
 * Gemini로 번역한 뒤 화면 위 자막 바에 띄우는 서비스.
 */
class CaptureService : Service() {

    companion object {
        const val ACTION_START = "com.example.thaisub.START"
        const val ACTION_STOP = "com.example.thaisub.STOP"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"

        private const val CHANNEL_ID = "subtitle"
        private const val NOTIF_ID = 1
        private const val SAMPLE_RATE = 16000
        private const val FRAME_SAMPLES = SAMPLE_RATE / 10   // 0.1초
        private const val VOICE_RMS = 250.0                   // 이보다 크면 '소리 있음'
        private const val RATE_LIMIT_PAUSE_MS = 30_000L       // 한도 초과 시 쉬는 시간
        private const val END_SILENCE_FRAMES = 4              // 0.4초 조용하면 끊기
        private const val MAX_PENDING = 2                     // 밀리면 오래된 조각은 버림

        @Volatile
        var isRunning = false
            private set
    }

    private val main = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var record: AudioRecord? = null
    private var captureThread: Thread? = null
    private var executor: ExecutorService? = null
    private var overlay: SubtitleOverlay? = null
    private var translator: GeminiTranslator? = null
    private val pending = AtomicInteger(0)

    // 자막 간격(0.1초 단위). 길수록 요청 수가 줄어 무료 한도에 덜 걸린다.
    private var minFrames = 30
    private var maxFrames = 80

    @Volatile
    private var pausedUntil = 0L

    @Volatile
    private var capturing = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                if (projection != null) return START_NOT_STICKY // 이미 실행 중
                startInForeground()
                try {
                    begin(intent)
                } catch (e: Exception) {
                    Toast.makeText(this, "시작 실패: ${e.message}", Toast.LENGTH_LONG).show()
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun begin(intent: Intent) {
        val code = intent.getIntExtra(EXTRA_CODE, 0)
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_DATA)
        }
        requireNotNull(data) { "화면 공유 허가 정보가 없어요" }

        val prefs = Prefs.get(this)
        translator = GeminiTranslator(
            apiKey = prefs.getString(Prefs.KEY_API, "")!!.trim(),
            model = prefs.getString(Prefs.KEY_MODEL, Prefs.DEFAULT_MODEL)!!.trim()
                .ifEmpty { Prefs.DEFAULT_MODEL },
            srcLang = prefs.getString(Prefs.KEY_SRC, Prefs.DEFAULT_SRC)!!,
            tgtLang = prefs.getString(Prefs.KEY_TGT, Prefs.DEFAULT_TGT)!!,
        )

        val mpm = getSystemService(MediaProjectionManager::class.java)
        val mp = mpm.getMediaProjection(code, data)
            ?: throw IllegalStateException("화면 공유를 시작하지 못했어요")
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                main.post { stopSelf() }
            }
        }, main)
        projection = mp

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw IllegalStateException("마이크(오디오 녹음) 권한이 필요해요")
        }

        val captureConfig = AudioPlaybackCaptureConfiguration.Builder(mp)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val rec = AudioRecord.Builder()
            .setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(minBuf, SAMPLE_RATE * 2))
            .setAudioPlaybackCaptureConfig(captureConfig)
            .build()
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            throw IllegalStateException("오디오 캡처를 초기화하지 못했어요")
        }
        record = rec

        when (prefs.getInt(Prefs.KEY_PACE, Prefs.DEFAULT_PACE)) {
            0 -> { minFrames = 15; maxFrames = 50 }    // 빠름: 1.5~5초
            2 -> { minFrames = 60; maxFrames = 120 }   // 절약: 6~12초
            else -> { minFrames = 30; maxFrames = 80 } // 보통: 3~8초
        }

        val size = prefs.getInt(Prefs.KEY_SIZE, Prefs.DEFAULT_SIZE).toFloat()
        overlay = SubtitleOverlay(this, size) { stopSelf() }.also {
            it.attach()
            it.showInfo("🎧 듣는 중… 영상을 틀어주세요")
        }

        executor = Executors.newSingleThreadExecutor()
        capturing = true
        isRunning = true
        rec.startRecording()
        captureThread = Thread({ captureLoop(rec) }, "audio-capture").also { it.start() }
    }

    /** 0.1초씩 읽으면서 말소리 구간을 잘라 번역 대기열에 넣는다. */
    private fun captureLoop(rec: AudioRecord) {
        val frame = ShortArray(FRAME_SAMPLES)
        val seg = ByteArrayOutputStream()
        var frames = 0
        var voiced = 0
        var silentTail = 0
        var silentRun = 0
        var warnedSilence = false

        while (capturing) {
            val n = rec.read(frame, 0, frame.size)
            if (n < 0) break
            if (n == 0) continue

            var sum = 0.0
            for (i in 0 until n) {
                val s = frame[i].toDouble()
                sum += s * s
            }
            val isVoice = sqrt(sum / n) > VOICE_RMS

            for (i in 0 until n) {
                val s = frame[i].toInt()
                seg.write(s and 0xff)
                seg.write((s shr 8) and 0xff)
            }
            frames++
            if (isVoice) {
                voiced++
                silentTail = 0
                silentRun = 0
                warnedSilence = false
            } else {
                silentTail++
                silentRun++
            }

            // 15초 넘게 아무 소리도 안 잡히면 한 번 안내
            if (silentRun >= 150 && !warnedSilence) {
                warnedSilence = true
                main.post {
                    overlay?.showInfo("소리가 안 잡혀요. 영상이 재생 중인데도 이러면 이 앱은 소리 녹음을 막아둔 거예요.")
                }
            }

            val endBySilence = voiced >= 3 && frames >= minFrames && silentTail >= END_SILENCE_FRAMES
            val endByMax = frames >= maxFrames
            if (endBySilence || endByMax) {
                if (voiced >= 3) submit(seg.toByteArray())
                seg.reset(); frames = 0; voiced = 0; silentTail = 0
            } else if (voiced == 0 && frames >= 10) {
                // 1초 동안 조용하면 버림 (무음은 보내지 않음)
                seg.reset(); frames = 0; silentTail = 0
            }
        }
    }

    private fun submit(pcm: ByteArray) {
        val ex = executor ?: return
        val tr = translator ?: return
        if (System.currentTimeMillis() < pausedUntil) return // 한도 초과로 잠시 쉬는 중
        if (pending.get() >= MAX_PENDING) return // 번역이 밀려 있으면 실시간 유지를 위해 건너뜀
        pending.incrementAndGet()
        try {
            ex.execute {
                try {
                    val text = tr.translate(Wav.fromPcm16(pcm, SAMPLE_RATE))
                    if (text.isNotEmpty()) main.post { overlay?.show(text) }
                } catch (e: RateLimitException) {
                    pausedUntil = System.currentTimeMillis() + RATE_LIMIT_PAUSE_MS
                    main.post { overlay?.showInfo("무료 사용 한도에 걸렸어요. 30초 쉬었다가 다시 할게요. 자주 뜨면 설정에서 '절약'을 고르세요.") }
                } catch (e: Exception) {
                    val msg = e.message ?: e.javaClass.simpleName
                    main.post { overlay?.showInfo("⚠ $msg") }
                } finally {
                    pending.decrementAndGet()
                }
            }
        } catch (e: Exception) {
            pending.decrementAndGet() // 종료 중이라 거절된 경우
        }
    }

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "번역 자막", NotificationManager.IMPORTANCE_LOW)
        )
        val stopPi = PendingIntent.getService(
            this, 1,
            Intent(this, CaptureService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val openPi = PendingIntent.getActivity(
            this, 2,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val notification: Notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("번역 자막 실행 중")
            .setContentText("영상 소리를 번역하고 있어요")
            .setContentIntent(openPi)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                    "중지",
                    stopPi
                ).build()
            )
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startForeground(
                NOTIF_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(
                NOTIF_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        }
    }

    override fun onDestroy() {
        capturing = false
        isRunning = false
        try { record?.stop() } catch (e: Exception) {}
        try { captureThread?.join(500) } catch (e: Exception) {}
        try { record?.release() } catch (e: Exception) {}
        record = null
        executor?.shutdownNow()
        executor = null
        try { projection?.stop() } catch (e: Exception) {}
        projection = null
        overlay?.detach()
        overlay = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
