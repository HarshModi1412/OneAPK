package com.onetapmanager.app

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.onetapmanager.app.web.PhoneServer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The app must show the real sign-in page, from the real backend, styled by ios.css. */
@RunWith(AndroidJUnit4::class)
class RealAppTest {

    @Test
    fun opensTheWebAppWithIosStyling() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertEquals(SIGN_IN_PAGE, waitFor(scenario, SIGN_IN_PAGE, PAGE))
        }
    }

    /** Signing up and the sales sums use the compiled libraries (cryptography, pandas, numpy). */
    @Test
    fun signsUpAndAddsUpSales() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertEquals(SIGN_IN_PAGE, waitFor(scenario, SIGN_IN_PAGE, PAGE))
            ask(scenario, USE_THE_APP)
            assertEquals(SALES, waitFor(scenario, SALES, "[window.phoneTest || \"waiting\"]"))
        }
    }

    /** GitHub's build has no Supabase address, so these tests cannot reach the real accounts. */
    @Test
    fun readsTheSupabaseAddressFromTheApk() {
        val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets
        assertEquals("", PhoneServer.textAsset(assets, "supabase.txt"))
        assertTrue(PhoneServer.textAsset(assets, "chaquopy/build.json").startsWith("{"))
    }

    private fun waitFor(scenario: ActivityScenario<MainActivity>, wanted: String, js: String): String {
        // The first launch unpacks Python and the backend, which is slow on an emulator.
        val giveUp = SystemClock.elapsedRealtime() + TimeUnit.MINUTES.toMillis(5)
        var seen = ask(scenario, js)
        while (seen != wanted && SystemClock.elapsedRealtime() < giveUp) {
            SystemClock.sleep(2000)
            seen = ask(scenario, js)
        }
        return seen
    }

    /** Runs [js], which must give a list, and joins the list with "|". */
    private fun ask(scenario: ActivityScenario<MainActivity>, js: String): String {
        var answer = ""
        val done = CountDownLatch(1)
        scenario.onActivity { activity ->
            val web = find(activity.window.decorView) ?: return@onActivity done.countDown()
            web.evaluateJavascript(js) {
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
        /** Page title, whether smart.js ran, and the accent colour, which smart.css and ios.css disagree on. */
        const val PAGE = """[document.title, typeof window.openJourney,
            getComputedStyle(document.documentElement).getPropertyValue("--primary-fill").trim()]"""
        const val SIGN_IN_PAGE = "One Tap Manager: Smart|function|#0071e3"

        const val USE_THE_APP = """(async () => {
            const call = async (method, path, token, body) => {
                const r = await fetch(path, { method, body: body && JSON.stringify(body), headers: {
                    "Content-Type": "application/json", "X-Session-Id": "phone-test", "Authorization": "Bearer " + token } });
                if (!r.ok) throw new Error(path + " " + r.status + " " + (await r.text()).slice(0, 300));
                return r.json();
            };
            const { token } = await call("POST", "/api/register", "", { email: "phone-test@example.com",
                password: "Correct-horse-9!", consent: { terms: true } });
            await call("POST", "/api/demo", token);
            const { kpis } = await call("GET", "/api/analytics", token);
            const { segments } = await call("GET", "/api/rfm", token);
            window.phoneTest = [kpis.revenue, kpis.orders, kpis.customers, ...segments.values].join(" ");
        })().catch((e) => { window.phoneTest = "failed: " + e.message; }); []"""

        /** What the website works out from the same sample data: sales, orders, customers, then each segment. */
        const val SALES = "1106793 726 359 102 81 72 63 41"
    }
}
