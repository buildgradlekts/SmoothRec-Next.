package com.smoothrec.app

import android.app.ActivityManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.util.AttributeSet
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import android.animation.ValueAnimator
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

internal data class GlassPalette(
    val isDark: Boolean,
    val backgroundTop: Int,
    val backgroundBottom: Int,
    val glowOne: Int,
    val glowTwo: Int,
    val surfaceTop: Int,
    val surfaceBottom: Int,
    val surfaceBorder: Int,
    val surfaceHighlight: Int,
    val textPrimary: Int,
    val textSecondary: Int,
    val accent: Int,
    val accentSecondary: Int,
    val warning: Int,
    val divider: Int,
    val ripple: Int,
) {
    companion object {
        fun light() = GlassPalette(
            isDark = false,
            backgroundTop = Color.rgb(232, 243, 240),
            backgroundBottom = Color.rgb(207, 225, 222),
            glowOne = Color.argb(105, 65, 155, 140),
            glowTwo = Color.argb(75, 235, 181, 111),
            surfaceTop = Color.argb(218, 255, 255, 255),
            surfaceBottom = Color.argb(176, 239, 249, 246),
            surfaceBorder = Color.argb(222, 255, 255, 255),
            surfaceHighlight = Color.argb(126, 255, 255, 255),
            textPrimary = Color.rgb(21, 44, 41),
            textSecondary = Color.rgb(74, 101, 96),
            accent = Color.rgb(0, 105, 92),
            accentSecondary = Color.rgb(183, 104, 23),
            warning = Color.rgb(191, 116, 31),
            divider = Color.argb(42, 0, 82, 72),
            ripple = Color.argb(35, 0, 105, 92),
        )

        fun dark() = GlassPalette(
            isDark = true,
            backgroundTop = Color.rgb(7, 27, 30),
            backgroundBottom = Color.rgb(10, 43, 47),
            glowOne = Color.argb(124, 26, 116, 103),
            glowTwo = Color.argb(82, 161, 98, 50),
            surfaceTop = Color.argb(205, 24, 57, 62),
            surfaceBottom = Color.argb(174, 13, 39, 45),
            surfaceBorder = Color.argb(91, 225, 255, 246),
            surfaceHighlight = Color.argb(56, 240, 255, 250),
            textPrimary = Color.rgb(236, 249, 246),
            textSecondary = Color.rgb(169, 197, 192),
            accent = Color.rgb(135, 231, 207),
            accentSecondary = Color.rgb(255, 198, 122),
            warning = Color.rgb(255, 190, 112),
            divider = Color.argb(42, 225, 255, 246),
            ripple = Color.argb(44, 135, 231, 207),
        )
    }
}

internal enum class GlassIcon {
    BRAND,
    SETTINGS,
    LIBRARY,
    BACK,
    RESOLUTION,
    FPS,
    QUALITY,
    AUDIO,
    MICROPHONE,
    WATERMARK,
    THEME,
    RECORD,
    SPARKLE,
}

internal object GlassSkin {
    fun surface(
        context: Context,
        palette: GlassPalette,
        radiusDp: Int,
        highlighted: Boolean = false,
    ): Drawable {
        val radius = context.dp(radiusDp).toFloat()
        val base = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(palette.surfaceTop, palette.surfaceBottom),
        ).apply {
            cornerRadius = radius
            setStroke(
                context.dp(1),
                if (highlighted) palette.accent.withOpacity(0.42f) else palette.surfaceBorder,
            )
        }
        val reflection = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(palette.surfaceHighlight, Color.TRANSPARENT),
        ).apply {
            cornerRadius = radius
        }
        return LayerDrawable(arrayOf(base, reflection)).apply {
            setLayerInset(1, context.dp(2), context.dp(2), context.dp(2), context.dp(30))
        }
    }

    fun clickableSurface(
        context: Context,
        palette: GlassPalette,
        radiusDp: Int,
    ): Drawable = RippleDrawable(
        ColorStateList.valueOf(palette.ripple),
        surface(context, palette, radiusDp, highlighted = true),
        null,
    )

    fun circle(palette: GlassPalette): Drawable =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(palette.accent.withOpacity(if (palette.isDark) 0.3f else 0.16f))
            setStroke(
                2,
                palette.accent.withOpacity(if (palette.isDark) 0.8f else 0.55f),
            )
        }
}

internal class LiquidBackdropView @JvmOverloads constructor(
    context: Context,
    private var palette: GlassPalette,
    attrs: AttributeSet? = null,
) : View(context, attrs) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val lowResourceMode: Boolean
    private var backgroundShader: LinearGradient? = null
    private var firstGlow: RadialGradient? = null
    private var secondGlow: RadialGradient? = null
    private val glowRect = RectF()

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        lowResourceMode = manager.isLowRamDevice || manager.memoryClass < 192
        updateBlurEffect()
    }

    fun updatePalette(value: GlassPalette) {
        palette = value
        rebuildShaders(width, height)
        invalidate()
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        rebuildShaders(width, height)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        paint.shader = backgroundShader
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)

        firstGlow?.let {
            paint.shader = it
            canvas.drawCircle(width * 0.1f, height * 0.18f, glowRect.width(), paint)
        }
        secondGlow?.let {
            paint.shader = it
            canvas.drawCircle(width * 0.92f, height * 0.68f, glowRect.height(), paint)
        }
        paint.shader = null

        if (!lowResourceMode) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = context.dp(1).toFloat()
            paint.color = palette.surfaceBorder.withOpacity(0.18f)
            canvas.drawCircle(width * 0.92f, height * 0.18f, context.dp(122).toFloat(), paint)
            paint.color = palette.accent.withOpacity(0.09f)
            canvas.drawCircle(width * 0.04f, height * 0.78f, context.dp(164).toFloat(), paint)
            paint.style = Paint.Style.FILL
        }
    }

    private fun rebuildShaders(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        backgroundShader = LinearGradient(
            0f,
            0f,
            width.toFloat(),
            height.toFloat(),
            palette.backgroundTop,
            palette.backgroundBottom,
            Shader.TileMode.CLAMP,
        )
        val firstRadius = width * if (lowResourceMode) 0.45f else 0.72f
        val secondRadius = width * if (lowResourceMode) 0.34f else 0.55f
        firstGlow = RadialGradient(
            width * 0.1f,
            height * 0.18f,
            firstRadius,
            intArrayOf(palette.glowOne, palette.glowOne.withOpacity(0f), Color.TRANSPARENT),
            null,
            Shader.TileMode.CLAMP,
        )
        secondGlow = RadialGradient(
            width * 0.92f,
            height * 0.68f,
            secondRadius,
            intArrayOf(palette.glowTwo, palette.glowTwo.withOpacity(0f), Color.TRANSPARENT),
            null,
            Shader.TileMode.CLAMP,
        )
        glowRect.set(0f, 0f, firstRadius, secondRadius)
    }

    private fun updateBlurEffect() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !lowResourceMode) {
            val radius = context.dp(24).toFloat()
            setRenderEffect(
                RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP),
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            setRenderEffect(null)
        }
    }
}

internal class GlassIconView(
    context: Context,
    private val icon: GlassIcon,
    private val palette: GlassPalette,
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.8f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = palette.accent
    }
    private val path = Path()
    private val bounds = RectF()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val scale = min(width, height) / 24f
        if (scale <= 0f) return
        canvas.save()
        canvas.translate((width - 24f * scale) / 2f, (height - 24f * scale) / 2f)
        canvas.scale(scale, scale)
        drawIcon(canvas)
        canvas.restore()
    }

    private fun drawIcon(canvas: Canvas) {
        paint.style = Paint.Style.STROKE
        paint.color = palette.accent
        when (icon) {
            GlassIcon.BRAND -> {
                drawBar(canvas, 4f, 10f, 14f, palette.accent)
                drawBar(canvas, 9f, 5f, 19f, palette.accentSecondary)
                drawBar(canvas, 14f, 8f, 16f, palette.accent)
                drawBar(canvas, 19f, 3f, 21f, palette.accent)
            }
            GlassIcon.SETTINGS -> {
                canvas.drawCircle(12f, 12f, 4f, paint)
                canvas.drawCircle(12f, 12f, 1.2f, paint)
                for (index in 0 until 8) {
                    val angle = index * Math.PI / 4.0
                    canvas.drawLine(
                        (12 + cos(angle) * 6.5).toFloat(),
                        (12 + sin(angle) * 6.5).toFloat(),
                        (12 + cos(angle) * 9).toFloat(),
                        (12 + sin(angle) * 9).toFloat(),
                        paint,
                    )
                }
            }
            GlassIcon.LIBRARY -> {
                bounds.set(3.5f, 4f, 20.5f, 20f)
                canvas.drawRoundRect(bounds, 2.5f, 2.5f, paint)
                canvas.drawLine(7f, 8f, 17f, 8f, paint)
                canvas.drawLine(7f, 12f, 17f, 12f, paint)
                canvas.drawLine(7f, 16f, 14f, 16f, paint)
            }
            GlassIcon.BACK -> {
                path.reset()
                path.moveTo(14.5f, 5f)
                path.lineTo(7.5f, 12f)
                path.lineTo(14.5f, 19f)
                canvas.drawPath(path, paint)
                canvas.drawLine(8f, 12f, 20f, 12f, paint)
            }
            GlassIcon.RESOLUTION -> {
                bounds.set(3f, 4.5f, 21f, 17f)
                canvas.drawRoundRect(bounds, 2f, 2f, paint)
                canvas.drawLine(8f, 20f, 16f, 20f, paint)
                canvas.drawLine(12f, 17.5f, 12f, 20f, paint)
            }
            GlassIcon.FPS -> {
                canvas.drawCircle(12f, 12f, 8.5f, paint)
                canvas.drawLine(12f, 12f, 12f, 6.5f, paint)
                canvas.drawLine(12f, 12f, 16f, 14.5f, paint)
                canvas.drawCircle(12f, 12f, 1f, paint)
            }
            GlassIcon.QUALITY -> {
                drawSparkle(canvas, 12f, 12f, 8f)
                drawSparkle(canvas, 18.5f, 5.5f, 3f)
                drawSparkle(canvas, 5f, 18.5f, 2.5f)
            }
            GlassIcon.AUDIO -> {
                path.reset()
                path.moveTo(4f, 10f)
                path.lineTo(8f, 10f)
                path.lineTo(13f, 6f)
                path.lineTo(13f, 18f)
                path.lineTo(8f, 14f)
                path.lineTo(4f, 14f)
                path.close()
                canvas.drawPath(path, paint)
                canvas.drawArc(11f, 7f, 20f, 17f, -55f, 110f, false, paint)
                canvas.drawArc(10f, 4f, 23f, 20f, -55f, 110f, false, paint)
            }
            GlassIcon.MICROPHONE -> {
                bounds.set(8f, 3f, 16f, 15f)
                canvas.drawRoundRect(bounds, 4f, 4f, paint)
                canvas.drawArc(5f, 7f, 19f, 19f, 0f, 180f, false, paint)
                canvas.drawLine(12f, 19f, 12f, 22f, paint)
                canvas.drawLine(8.5f, 22f, 15.5f, 22f, paint)
            }
            GlassIcon.WATERMARK -> {
                bounds.set(4f, 4f, 20f, 20f)
                canvas.drawRoundRect(bounds, 2f, 2f, paint)
                canvas.drawLine(8f, 8f, 16f, 8f, paint)
                canvas.drawLine(12f, 8f, 12f, 17f, paint)
            }
            GlassIcon.THEME -> {
                canvas.drawCircle(12f, 12f, 4.5f, paint)
                for (index in 0 until 8) {
                    val angle = index * Math.PI / 4.0
                    canvas.drawLine(
                        (12 + cos(angle) * 7).toFloat(),
                        (12 + sin(angle) * 7).toFloat(),
                        (12 + cos(angle) * 9.5).toFloat(),
                        (12 + sin(angle) * 9.5).toFloat(),
                        paint,
                    )
                }
            }
            GlassIcon.RECORD -> {
                paint.style = Paint.Style.FILL
                paint.color = palette.accentSecondary
                canvas.drawCircle(12f, 12f, 6f, paint)
            }
            GlassIcon.SPARKLE -> drawSparkle(canvas, 12f, 12f, 7f)
        }
    }

    private fun drawBar(canvas: Canvas, x: Float, top: Float, bottom: Float, color: Int) {
        paint.color = color
        paint.strokeWidth = 2.2f
        canvas.drawLine(x, top, x, bottom, paint)
        paint.strokeWidth = 1.8f
    }

    private fun drawSparkle(canvas: Canvas, x: Float, y: Float, radius: Float) {
        path.reset()
        path.moveTo(x, y - radius)
        path.lineTo(x, y + radius)
        path.moveTo(x - radius, y)
        path.lineTo(x + radius, y)
        path.moveTo(x - radius * 0.62f, y - radius * 0.62f)
        path.lineTo(x + radius * 0.62f, y + radius * 0.62f)
        path.moveTo(x + radius * 0.62f, y - radius * 0.62f)
        path.lineTo(x - radius * 0.62f, y + radius * 0.62f)
        canvas.drawPath(path, paint)
    }
}

internal class GlassToggleView(
    context: Context,
    private val palette: GlassPalette,
    checked: Boolean,
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val track = RectF()
    private var checkedState = checked
    private var progress = if (checked) 1f else 0f
    private var changeListener: ((Boolean) -> Unit)? = null

    init {
        isClickable = true
        isFocusable = true
        setOnClickListener {
            setChecked(!checkedState, animate = true)
            changeListener?.invoke(checkedState)
        }
    }

    fun setOnCheckedChangeListener(listener: (Boolean) -> Unit) {
        changeListener = listener
    }

    private fun setChecked(value: Boolean, animate: Boolean) {
        checkedState = value
        if (animate) {
            ValueAnimator.ofFloat(progress, if (value) 1f else 0f).apply {
                duration = 160
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    progress = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        } else {
            progress = if (value) 1f else 0f
            invalidate()
        }
        sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_CLICKED)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val density = resources.displayMetrics.density
        canvas.save()
        canvas.scale(density, density)
        track.set(1f, 1f, 47f, 29f)
        paint.style = Paint.Style.FILL
        paint.color = blend(palette.surfaceBottom, palette.accent, progress * 0.88f)
        canvas.drawRoundRect(track, 14f, 14f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1f
        paint.color = palette.surfaceBorder
        canvas.drawRoundRect(track, 14f, 14f, paint)
        paint.style = Paint.Style.FILL
        paint.color = if (palette.isDark) Color.rgb(244, 251, 249) else Color.WHITE
        canvas.drawCircle(12f + progress * 20f, 15f, 8.5f, paint)
        canvas.restore()
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.Switch"
        info.isCheckable = true
        info.isChecked = checkedState
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun blend(from: Int, to: Int, ratio: Float): Int {
        val value = ratio.coerceIn(0f, 1f)
        val inverse = 1f - value
        return Color.argb(
            (Color.alpha(from) * inverse + Color.alpha(to) * value).toInt(),
            (Color.red(from) * inverse + Color.red(to) * value).toInt(),
            (Color.green(from) * inverse + Color.green(to) * value).toInt(),
            (Color.blue(from) * inverse + Color.blue(to) * value).toInt(),
        )
    }
}

private fun Int.withOpacity(opacity: Float): Int =
    Color.argb((Color.alpha(this) * opacity.coerceIn(0f, 1f)).toInt(), Color.red(this), Color.green(this), Color.blue(this))

private fun Context.dp(value: Int): Int =
    (value * resources.displayMetrics.density).toInt()
