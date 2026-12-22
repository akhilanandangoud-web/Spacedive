package com.spacedive.mobile

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView

class SkydiveOverlay(private val context: Context) {

    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var root: FrameLayout? = null
    private var pointerView: SkydivePointerView? = null
    private var hideBubbleRunnable: Runnable? = null

    fun attach() {
        mainHandler.post {
            if (root != null) return@post
            try {
                val container = FrameLayout(context)
                val ptr = SkydivePointerView(context)
                container.addView(ptr, FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
                ))
                pointerView = ptr

                val params = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.START
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        layoutInDisplayCutoutMode =
                            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    }
                }
                wm.addView(container, params)
                root = container
            } catch (_: Throwable) {}
        }
    }

    fun detach() {
        mainHandler.post {
            try { root?.let { wm.removeViewImmediate(it) } } catch (_: Throwable) {}
            root = null; pointerView = null
        }
    }

    fun showCursorWithBubble(message: String, autoHideBubbleMs: Long = 2000L) {
        mainHandler.post {
            if (root == null) attach()
            hideBubbleRunnable?.let { mainHandler.removeCallbacks(it) }
            pointerView?.showIdle()
            pointerView?.showBubble(message)
            if (autoHideBubbleMs > 0L) {
                val r = Runnable { pointerView?.hideBubble() }
                hideBubbleRunnable = r
                mainHandler.postDelayed(r, autoHideBubbleMs)
            }
        }
    }

    fun hideBubble() { mainHandler.post { pointerView?.hideBubble() } }
    fun showCursorIdle() { mainHandler.post { if (root == null) attach(); pointerView?.showIdle() } }
    fun pulseHearing(active: Boolean) { mainHandler.post { pointerView?.setHearing(active) } }

    fun hideAll() {
        mainHandler.post {
            hideBubbleRunnable?.let { mainHandler.removeCallbacks(it) }
            pointerView?.hideBubble()
            pointerView?.hide()
        }
    }

    fun glideAndTap(x: Float, y: Float) {
        mainHandler.post {
            if (root == null) attach()
            pointerView?.hideBubble()
            pointerView?.moveToAndTap(x, y)
        }
    }

    fun glideDrag(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 650L) {
        mainHandler.post {
            if (root == null) attach()
            pointerView?.hideBubble()
            pointerView?.moveDrag(x1, y1, x2, y2, durationMs)
        }
    }

    private class SkydivePointerView(context: Context) : FrameLayout(context) {
        private val density = context.resources.displayMetrics.density
        private val glideInterp = PathInterpolator(0.2f, 0f, 0.15f, 1f)
        private val cursorSize = (36 * density).toInt()

        private val pulseRing = TapPulseView(context)
        private val cursorImg = ImageView(context).apply {
            setImageResource(R.drawable.ic_skydive_cursor)
            alpha = 0f; visibility = View.INVISIBLE
        }
        private val bubbleTv = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding((12 * density).toInt(), (7 * density).toInt(), (12 * density).toInt(), (7 * density).toInt())
            maxLines = 3
            maxWidth = (context.resources.displayMetrics.widthPixels * 0.62f).toInt()
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 18f * density
                setColor(Color.parseColor("#E8121318"))
                setStroke((1 * density).toInt(), Color.parseColor("#35FFFFFF"))
            }
            elevation = 8f * density
            alpha = 0f; visibility = View.GONE
        }

        private var idleRock: ObjectAnimator? = null
        private var curX = 0f; private var curY = 0f; private var initialized = false

        init {
            setWillNotDraw(true)
            addView(pulseRing, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            addView(cursorImg, LayoutParams(cursorSize, cursorSize))
            addView(bubbleTv, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }

        private fun ensureInit() {
            if (initialized) return
            val dm = context.resources.displayMetrics
            curX = dm.widthPixels * 0.34f; curY = dm.heightPixels * 0.32f
            cursorImg.translationX = curX; cursorImg.translationY = curY
            initialized = true
        }

        fun showBubble(msg: String) {
            ensureInit()
            val dm = context.resources.displayMetrics
            bubbleTv.text = msg
            bubbleTv.translationX = (curX + 38f * density).coerceIn(16f * density, dm.widthPixels * 0.55f)
            bubbleTv.translationY = (curY - 12f * density).coerceIn(48f * density, dm.heightPixels - 120f * density)
            bubbleTv.visibility = View.VISIBLE
            bubbleTv.animate().cancel()
            bubbleTv.animate().alpha(1f).setDuration(160).start()
        }

        fun hideBubble() {
            if (bubbleTv.visibility != View.VISIBLE) return
            bubbleTv.animate().cancel()
            bubbleTv.animate().alpha(0f).setDuration(220).withEndAction { bubbleTv.visibility = View.GONE }.start()
        }

        fun setHearing(active: Boolean) {
            if (cursorImg.visibility != View.VISIBLE) return
            val s = if (active) 1.12f else 1.0f
            cursorImg.animate().scaleX(s).scaleY(s).setDuration(140).start()
        }

        fun showIdle() {
            ensureInit()
            cursorImg.visibility = View.VISIBLE
            cursorImg.animate().cancel()
            cursorImg.animate().alpha(1f).setDuration(200).start()
            if (idleRock == null) {
                idleRock = ObjectAnimator.ofFloat(cursorImg, View.ROTATION, -7f, 7f).apply {
                    duration = 1350; repeatCount = ValueAnimator.INFINITE
                    repeatMode = ValueAnimator.REVERSE; interpolator = LinearInterpolator(); start()
                }
            }
        }

        fun hide() {
            idleRock?.cancel(); idleRock = null; cursorImg.rotation = 0f
            cursorImg.animate().cancel()
            cursorImg.animate().alpha(0f).setDuration(220).withEndAction { cursorImg.visibility = View.INVISIBLE }.start()
        }

        fun moveToAndTap(x: Float, y: Float) {
            ensureInit()
            idleRock?.cancel(); idleRock = null; cursorImg.rotation = 0f
            cursorImg.visibility = View.VISIBLE; cursorImg.alpha = 1f
            val tx = x - 3f * density; val ty = y - 3f * density
            AnimatorSet().apply {
                playTogether(
                    ObjectAnimator.ofFloat(cursorImg, View.TRANSLATION_X, curX, tx),
                    ObjectAnimator.ofFloat(cursorImg, View.TRANSLATION_Y, curY, ty)
                )
                duration = 250; interpolator = glideInterp; start()
            }
            curX = tx; curY = ty
            postDelayed({
                cursorImg.animate().scaleX(0.82f).scaleY(0.82f).setDuration(75).withEndAction {
                    cursorImg.animate().scaleX(1f).scaleY(1f).setDuration(130).start()
                }.start()
                pulseRing.trigger(x, y)
            }, 220L)
        }

        fun moveDrag(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long) {
            ensureInit()
            idleRock?.cancel(); idleRock = null; cursorImg.rotation = 0f
            cursorImg.visibility = View.VISIBLE; cursorImg.alpha = 1f
            val tipX = 3f * density; val tipY = 3f * density
            AnimatorSet().apply {
                playTogether(
                    ObjectAnimator.ofFloat(cursorImg, View.TRANSLATION_X, curX, x1 - tipX),
                    ObjectAnimator.ofFloat(cursorImg, View.TRANSLATION_Y, curY, y1 - tipY)
                )
                duration = 200; interpolator = glideInterp; start()
            }
            postDelayed({
                pulseRing.trigger(x1, y1)
                cursorImg.animate().scaleX(0.86f).scaleY(0.86f).setDuration(80).start()
                AnimatorSet().apply {
                    playTogether(
                        ObjectAnimator.ofFloat(cursorImg, View.TRANSLATION_X, x1 - tipX, x2 - tipX),
                        ObjectAnimator.ofFloat(cursorImg, View.TRANSLATION_Y, y1 - tipY, y2 - tipY)
                    )
                    duration = durationMs; interpolator = glideInterp; start()
                }
                postDelayed({
                    cursorImg.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                    pulseRing.trigger(x2, y2)
                }, durationMs)
            }, 210L)
            curX = x2 - tipX; curY = y2 - tipY
        }

        private class TapPulseView(context: Context) : View(context) {
            private val density = context.resources.displayMetrics.density
            private var px = 0f; private var py = 0f; private var progress = 1f
            private var anim: ValueAnimator? = null
            private val outerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 2.6f * density
            }
            private val innerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#60A5FA"); style = Paint.Style.STROKE; strokeWidth = 2.0f * density
            }
            fun trigger(x: Float, y: Float) {
                px = x; py = y; anim?.cancel()
                anim = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 440; interpolator = DecelerateInterpolator()
                    addUpdateListener { progress = it.animatedValue as Float; invalidate() }
                    start()
                }
            }
            override fun onDraw(canvas: Canvas) {
                if (progress >= 1f) return
                val alpha = ((1f - progress) * 235).toInt().coerceIn(0, 255)
                outerPaint.alpha = alpha; innerPaint.alpha = alpha
                canvas.drawCircle(px, py, (10f + 32f * progress) * density, outerPaint)
                canvas.drawCircle(px, py, (4f + 18f * progress) * density, innerPaint)
            }
        }
    }
}
