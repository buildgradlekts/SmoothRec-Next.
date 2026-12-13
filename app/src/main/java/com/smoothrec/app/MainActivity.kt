package com.smoothrec.app

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(32.dp, 32.dp, 32.dp, 32.dp)
            setBackgroundColor(color(R.color.screen_background))
        }

        content.addView(
            TextView(this).apply {
                text = getString(R.string.welcome_title)
                textSize = 28f
                setTextColor(color(R.color.text_primary))
                gravity = Gravity.CENTER
            },
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )

        content.addView(
            TextView(this).apply {
                text = getString(R.string.welcome_message)
                textSize = 16f
                setTextColor(color(R.color.text_secondary))
                gravity = Gravity.CENTER
                setPadding(0, 12.dp, 0, 0)
            },
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )

        setContentView(content)
    }

    private val Int.dp: Int
        get() = (this * resources.displayMetrics.density).toInt()

    private fun color(colorRes: Int): Int = getColor(colorRes)
}
