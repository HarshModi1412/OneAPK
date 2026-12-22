package com.onetapmanager.app.web

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView

/** Shown while the backend starts, and when it cannot. Colours and logo are from ios.css. */
class StartScreen(context: Context, dark: Boolean, onRetry: () -> Unit) : LinearLayout(context) {

    private val spinner = ProgressBar(context)
    private val message = TextView(context)
    private val retry = Button(context)

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(24), dp(24), dp(24), dp(24))
        setBackgroundColor(pageColour(dark))
        isClickable = true       // taps must not reach the page underneath

        val ink = Color.parseColor(if (dark) "#E5E5EA" else "#1C1C1E")
        addView(TextView(context).apply {
            text = "1T"
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#4AA3FF"), Color.parseColor("#0A63D8"))
            ).apply { cornerRadius = dp(17).toFloat() }
        }, LayoutParams(dp(72), dp(72)))
        addView(TextView(context).apply {
            text = "One Tap Manager"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ink)
        }, spaced(16))
        addView(spinner, LayoutParams(dp(28), dp(28)).apply { topMargin = dp(24) })
        addView(message.apply {
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(ink)
        }, spaced(24))
        addView(retry.apply {
            text = "Try again"
            setOnClickListener { onRetry() }
        }, spaced(16))
        showProgress()
    }

    fun showProgress() {
        visibility = VISIBLE
        spinner.visibility = VISIBLE
        message.visibility = GONE
        retry.visibility = GONE
    }

    fun showError(text: String) {
        visibility = VISIBLE
        spinner.visibility = GONE
        message.text = text
        message.visibility = VISIBLE
        retry.visibility = VISIBLE
    }

    private fun spaced(top: Int) =
        LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    companion object {
        /** The page's own theme-color values (smart.html). */
        fun pageColour(dark: Boolean) = Color.parseColor(if (dark) "#000000" else "#F2F2F7")
    }
}
