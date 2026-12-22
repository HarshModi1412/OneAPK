package com.onetapmanager.app

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** The app must show the real sign-in page, from the real backend, styled by ios.css. */
@RunWith(AndroidJUnit4::class)
class RealAppTest {

    @Test
    fun opensTheWebAppWithIosStyling() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            // The first launch unpacks Python and the backend, which is slow on an emulator.
            val giveUp = SystemClock.elapsedRealtime() + TimeUnit.MINUTES.toMillis(5)
            var seen = ask(scenario)
            while (seen != EXPECTED && SystemClock.elapsedRealtime() < giveUp) {
                SystemClock.sleep(2000)
                seen = ask(scenario)
            }
            assertEquals(EXPECTED, seen)
        }
    }

    /** Page title, whether smart.js ran, and the accent colour, which smart.css and ios.css disagree on. */
    private fun ask(scenario: ActivityScenario<MainActivity>): String {
        var answer = ""
        val done = CountDownLatch(1)
        scenario.onActivity { activity ->
            val web = find(activity.window.decorView) ?: return@onActivity done.countDown()
            web.evaluateJavascript(
                """[document.title, typeof window.openJourney,
                    getComputedStyle(document.documentElement).getPropertyValue("--primary-fill").trim()]"""
            ) {
                answer = JSONArray(if (it == "null") "[]" else it).join("|").replace("\"", "")
                done.countDown()
            }
        }
        done.await(20, TimeUnit.SECONDS)
        return answer
    }

    private fun find(view: View): WebView? {
        if (view is WebView) return view
        if (view !is ViewGroup) return null
        return (0 until view.childCount).firstNotNullOfOrNull { find(view.getChildAt(it)) }
    }

    private companion object {
        const val EXPECTED = "One Tap Manager: Smart|function|#0071e3"
    }
}
