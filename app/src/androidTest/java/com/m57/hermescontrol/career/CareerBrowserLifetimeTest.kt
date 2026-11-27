package com.m57.hermescontrol.career

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.viewinterop.AndroidView
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Offline regressions for browser disposal and Activity ownership. */
class CareerBrowserLifetimeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val policy = checkNotNull(CareerBrowserPolicy.create("https://portal.example.test/company/login"))

    private fun browser(context: android.content.Context) =
        CareerBrowserWebView(context, policy, {}, { _, _ -> }, {}, {})

    @Test
    fun closingAndOpeningAnotherBrowserPreservesActivity() {
        val shown = mutableStateOf(true)
        lateinit var current: CareerBrowserWebView
        compose.setContent {
            if (shown.value) {
                AndroidView(
                    factory = { context ->
                        CareerBrowserHost(context).also {
                            current = browser(context)
                            it.attachBrowser(current)
                        }
                    },
                    onRelease = { it.disposeBrowser() },
                )
            }
        }
        repeat(3) {
            lateinit var removed: CareerBrowserWebView
            compose.runOnIdle {
                removed = current
                shown.value = false
            }
            compose.waitForIdle()
            compose.runOnIdle {
                assertTrue(removed.isDisposed)
                assertFalse(compose.activity.isFinishing)
                assertFalse(compose.activity.isDestroyed)
                shown.value = true
            }
            compose.waitForIdle()
            compose.runOnIdle {
                assertNotSame(removed, current)
                assertFalse(current.isDisposed)
            }
        }
    }

    @Test
    fun activityRecreationDisposesOldBrowserAndAllowsReplacement() {
        lateinit var old: CareerBrowserWebView
        compose.setContent {
            AndroidView(
                factory = { context ->
                    CareerBrowserHost(context).also {
                        old = browser(context)
                        it.attachBrowser(old)
                    }
                },
                onRelease = { it.disposeBrowser() },
            )
        }
        val oldActivity = compose.activity
        compose.activityRule.scenario.recreate()
        compose.activityRule.scenario.onActivity { activity ->
            assertNotSame(oldActivity, activity)
            assertTrue(oldActivity.isDestroyed)
            assertTrue(old.isDisposed)
            val replacement = browser(activity)
            try {
                assertFalse(replacement.isDisposed)
                assertFalse(activity.isDestroyed)
            } finally {
                replacement.dispose()
            }
        }
    }
}
