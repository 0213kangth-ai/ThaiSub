package com.example.thaisub

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    companion object {
        private const val REQ_CAPTURE = 1001
        private const val REQ_PERMS = 1002
        private const val MIN_SIZE = 14
    }

    private lateinit var keyInput: EditText
    private lateinit var modelInput: EditText
    private lateinit var srcInput: EditText
    private lateinit var tgtInput: EditText
    private lateinit var sizeLabel: TextView
    private lateinit var sizeBar: SeekBar
    private lateinit var statusText: TextView
    private lateinit var paceGroup: RadioGroup
    private val paceIds = intArrayOf(7001, 7002, 7003)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = Prefs.get(this)
        val pad = dp(18)

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        col.addView(TextView(this).apply {
            text = "다른 앱(유튜브, 틱톡, 인스타 라이브 등)에서 나오는 소리를 듣고 번역 자막을 화면 위에 띄워요."
            textSize = 16f
        })

        col.addView(label("Gemini API 키"))
        keyInput = EditText(this).apply {
            setText(prefs.getString(Prefs.KEY_API, ""))
            hint = "AIza... (aistudio.google.com에서 발급)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSingleLine = true
        }
        col.addView(keyInput)

        col.addView(label("원래 언어 → 번역할 언어"))
        val langRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        srcInput = EditText(this).apply {
            setText(prefs.getString(Prefs.KEY_SRC, Prefs.DEFAULT_SRC))
            isSingleLine = true
        }
        tgtInput = EditText(this).apply {
            setText(prefs.getString(Prefs.KEY_TGT, Prefs.DEFAULT_TGT))
            isSingleLine = true
        }
        langRow.addView(srcInput, LinearLayout.LayoutParams(0, -2, 1f))
        langRow.addView(TextView(this).apply { text = "  →  "; textSize = 18f })
        langRow.addView(tgtInput, LinearLayout.LayoutParams(0, -2, 1f))
        col.addView(langRow)

        col.addView(label("모델 (보통은 그대로 두세요)"))
        modelInput = EditText(this).apply {
            setText(prefs.getString(Prefs.KEY_MODEL, Prefs.DEFAULT_MODEL))
            isSingleLine = true
        }
        col.addView(modelInput)

        sizeLabel = label("")
        col.addView(sizeLabel)
        val savedSize = prefs.getInt(Prefs.KEY_SIZE, Prefs.DEFAULT_SIZE)
        sizeLabel.text = "자막 글자 크기: $savedSize"
        sizeBar = SeekBar(this).apply {
            max = 26
            progress = savedSize - MIN_SIZE
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    sizeLabel.text = "자막 글자 크기: ${p + MIN_SIZE}"
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        col.addView(sizeBar)

        col.addView(label("자막 간격 (무료 한도에 자주 걸리면 '절약')"))
        paceGroup = RadioGroup(this).apply { orientation = LinearLayout.HORIZONTAL }
        val paceNames = arrayOf("빠름", "보통", "절약")
        for (i in paceNames.indices) {
            paceGroup.addView(RadioButton(this).apply {
                id = paceIds[i]
                text = paceNames[i]
            })
        }
        paceGroup.check(paceIds[prefs.getInt(Prefs.KEY_PACE, Prefs.DEFAULT_PACE).coerceIn(0, 2)])
        col.addView(paceGroup)

        val startBtn = Button(this).apply {
            text = "자막 시작"
            setOnClickListener { startFlow() }
        }
        val stopBtn = Button(this).apply {
            text = "중지"
            setOnClickListener {
                startService(Intent(this@MainActivity, CaptureService::class.java).setAction(CaptureService.ACTION_STOP))
                statusText.postDelayed({ updateStatus() }, 300)
            }
        }
        col.addView(startBtn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20) })
        col.addView(stopBtn, LinearLayout.LayoutParams(-1, -2))

        statusText = TextView(this).apply {
            textSize = 15f
            setPadding(0, dp(12), 0, 0)
        }
        col.addView(statusText)

        col.addView(TextView(this).apply {
            textSize = 13f
            setPadding(0, dp(20), 0, 0)
            text = "사용법\n" +
                "1. API 키를 넣고 '자막 시작'\n" +
                "2. '다른 앱 위에 표시' 허용 → 뒤로 와서 다시 '자막 시작'\n" +
                "3. 녹음·알림 권한 허용\n" +
                "4. 화면 공유 창에서 '전체 화면' 선택 후 시작\n" +
                "5. 유튜브·틱톡 등을 열고 영상 재생\n\n" +
                "자막 바는 손가락으로 끌어서 옮길 수 있고, ✕를 누르면 꺼져요."
        })

        setContentView(ScrollView(this).apply {
            fitsSystemWindows = true
            addView(col)
        })
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
    }

    private fun updateStatus() {
        statusText.text = if (CaptureService.isRunning) "● 자막 실행 중" else "○ 꺼져 있음"
    }

    private fun saveSettings() {
        Prefs.get(this).edit()
            .putString(Prefs.KEY_API, keyInput.text.toString().trim())
            .putString(Prefs.KEY_MODEL, modelInput.text.toString().trim())
            .putString(Prefs.KEY_SRC, srcInput.text.toString().trim().ifEmpty { Prefs.DEFAULT_SRC })
            .putString(Prefs.KEY_TGT, tgtInput.text.toString().trim().ifEmpty { Prefs.DEFAULT_TGT })
            .putInt(Prefs.KEY_SIZE, sizeBar.progress + MIN_SIZE)
            .putInt(Prefs.KEY_PACE, paceIds.indexOf(paceGroup.checkedRadioButtonId).coerceAtLeast(0))
            .apply()
    }

    private fun startFlow() {
        saveSettings()
        if (keyInput.text.isBlank()) {
            toast("Gemini API 키를 먼저 넣어주세요")
            return
        }
        if (CaptureService.isRunning) {
            toast("이미 실행 중이에요")
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            toast("'번역 자막'의 다른 앱 위에 표시를 켠 다음 돌아와서 다시 눌러주세요")
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
            return
        }
        val needed = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            needed += Manifest.permission.RECORD_AUDIO
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            needed += Manifest.permission.POST_NOTIFICATIONS
        }
        if (needed.isNotEmpty()) {
            requestPermissions(needed.toTypedArray(), REQ_PERMS)
            return
        }

        val mpm = getSystemService(MediaProjectionManager::class.java)
        val captureIntent = if (Build.VERSION.SDK_INT >= 34) {
            // 앱 하나가 아니라 전체 화면을 공유해야 모든 앱의 소리를 받을 수 있다
            mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            mpm.createScreenCaptureIntent()
        }
        startActivityForResult(captureIntent, REQ_CAPTURE)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_PERMS) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startFlow()
        } else {
            toast("오디오 녹음 권한이 있어야 영상 소리를 받을 수 있어요")
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_CAPTURE) return
        if (resultCode != RESULT_OK || data == null) {
            toast("화면 공유를 허용해야 자막을 띄울 수 있어요")
            return
        }
        val svc = Intent(this, CaptureService::class.java)
            .setAction(CaptureService.ACTION_START)
            .putExtra(CaptureService.EXTRA_CODE, resultCode)
            .putExtra(CaptureService.EXTRA_DATA, data)
        startForegroundService(svc)
        toast("자막 시작! 이제 영상 앱을 열어주세요")
        statusText.postDelayed({ updateStatus() }, 500)
    }

    private fun label(t: String) = TextView(this).apply {
        text = t
        textSize = 14f
        setPadding(0, dp(14), 0, dp(2))
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
