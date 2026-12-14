package com.example.thaisub

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

/** 다른 앱 위에 떠 있는 자막 바. 손가락으로 끌어서 옮길 수 있다. */
class SubtitleOverlay(
    private val ctx: Context,
    textSizeSp: Float,
    private val onClose: () -> Unit,
) {
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val lines = ArrayDeque<String>()
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private val textView: TextView
    private val closeBtn: TextView
    private val root: LinearLayout
    private val params: WindowManager.LayoutParams
    private var attached = false

    init {
        val dm = ctx.resources.displayMetrics

        textView = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            maxWidth = (dm.widthPixels * 0.85).toInt()
            setPadding(dp(14), dp(8), dp(14), dp(8))
            setShadowLayer(4f, 0f, 0f, Color.BLACK)
            background = GradientDrawable().apply {
                setColor(0xB3000000.toInt())
                cornerRadius = dp(10).toFloat()
            }
            visibility = View.GONE
        }

        closeBtn = TextView(ctx).apply {
            text = "✕"
            setTextColor(Color.WHITE)
            textSize = 14f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x99000000.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(dp(30), dp(30)).apply { leftMargin = dp(6) }
        }

        root = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(textView)
            addView(closeBtn)
        }

        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = (dm.heightPixels * 0.72).toInt()
        }

        textView.setOnTouchListener(DragListener(null))
        closeBtn.setOnTouchListener(DragListener { onClose() })
    }

    private val clearRunnable = Runnable {
        lines.clear()
        textView.text = ""
        textView.visibility = View.GONE
    }

    fun attach() {
        if (!attached) {
            wm.addView(root, params)
            attached = true
        }
    }

    fun detach() {
        handler.removeCallbacksAndMessages(null)
        if (attached) {
            try { wm.removeView(root) } catch (e: Exception) {}
            attached = false
        }
    }

    /** 번역 자막 한 줄 추가 (최근 2줄만 보여준다). */
    fun show(text: String) {
        lines.addLast(text)
        while (lines.size > 2) lines.removeFirst()
        display(lines.joinToString("\n"), Color.WHITE, 7000)
    }

    /** 안내·오류 메시지 (노란 글씨, 잠깐 표시). */
    fun showInfo(text: String) {
        display(text, Color.YELLOW, 5000)
    }

    private fun display(text: String, color: Int, hideAfterMs: Long) {
        textView.text = text
        textView.setTextColor(color)
        textView.visibility = View.VISIBLE
        handler.removeCallbacks(clearRunnable)
        handler.postDelayed(clearRunnable, hideAfterMs)
    }

    private fun dp(v: Int): Int = (v * ctx.resources.displayMetrics.density).toInt()

    private inner class DragListener(private val onTap: (() -> Unit)?) : View.OnTouchListener {
        private var startX = 0
        private var startY = 0
        private var downX = 0f
        private var downY = 0f
        private var moved = false

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    downX = e.rawX
                    downY = e.rawY
                    moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (e.rawX - downX).toInt()
                    val dy = (e.rawY - downY).toInt()
                    if (abs(dx) > slop || abs(dy) > slop) moved = true
                    if (moved && attached) {
                        params.x = startX + dx
                        params.y = startY + dy
                        wm.updateViewLayout(root, params)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        v.performClick()
                        onTap?.invoke()
                    }
                }
            }
            return true
        }
    }
}
