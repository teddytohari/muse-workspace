package id.ncholis.muse

import android.webkit.CookieManager
import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WebViewProfileIsolationTest {
    @Test fun clearingDefaultProfileDoesNotClearNamedProfileCookies() {
        assertTrue(
            "WebView provider must support MULTI_PROFILE for this isolation test",
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
        )

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val url = "https://example.com/"
        val cookieName = "muse_stage1_" + UUID.randomUUID().toString().replace("-", "")
        val sentinelCookieName = "muse_stage1_keep_" + UUID.randomUUID().toString().replace("-", "")
        val profileName = "muse-stage1-" + UUID.randomUUID()
        val createdProfiles = LinkedHashSet<String>()
        val activeWebViews = mutableListOf<WebView>()
        var namedCookieManager: CookieManager? = null
        var defaultCookieManager: CookieManager? = null

        try {
            instrumentation.runOnMainSync {
                val store = ProfileStore.getInstance()
                createdProfiles += profileName
                namedCookieManager = store.getOrCreateProfile(profileName).cookieManager
                defaultCookieManager = CookieManager.getInstance()
                defaultCookieManager!!.setCookie(url, "$cookieName=default; Path=/; Secure")
                defaultCookieManager!!.setCookie(url, "$sentinelCookieName=keep; Path=/; Secure")
                namedCookieManager!!.setCookie(url, "$cookieName=named; Path=/; Secure")
                defaultCookieManager!!.flush()
                namedCookieManager!!.flush()
            }
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                assertTrue(defaultCookieManager!!.getCookie(url).orEmpty().contains("$cookieName=default"))
                assertTrue(defaultCookieManager!!.getCookie(url).orEmpty().contains("$sentinelCookieName=keep"))
                assertTrue(namedCookieManager!!.getCookie(url).orEmpty().contains("$cookieName=named"))
            }

            // Expire only the test-owned marker on the default profile; never call
            // removeAllCookies() or WebStorage.deleteAllData() on the default profile.
            instrumentation.runOnMainSync {
                defaultCookieManager!!.setCookie(url, "$cookieName=; Max-Age=0; Path=/; Secure")
                defaultCookieManager!!.flush()
            }
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                val defaultCookies = defaultCookieManager!!.getCookie(url).orEmpty()
                assertFalse("Default profile test marker cookie should be cleared", defaultCookies.contains("$cookieName="))
                assertTrue("Unrelated default profile cookie must remain untouched", defaultCookies.contains("$sentinelCookieName=keep"))
                assertTrue(
                    "Named profile cookie was affected by default-profile marker cleanup",
                    namedCookieManager!!.getCookie(url).orEmpty().contains("$cookieName=named")
                )
            }
        } finally {
            WebViewTestCleanup.cleanupOnMainSync(
                instrumentation = instrumentation,
                webViews = activeWebViews.toList(),
                defaultCookieManager = defaultCookieManager,
                defaultCookieMarkers = listOf(url to cookieName, url to sentinelCookieName),
                namedProfiles = createdProfiles.map { Triple(it, url, listOf(cookieName)) },
            )
        }
    }

    @Test fun namedProfilesKeepIndependentCookieStores() {
        assertTrue(
            "WebView provider must support MULTI_PROFILE for this isolation test",
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
        )

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val url = "https://example.com/"
        val cookieName = "muse_stage1_" + UUID.randomUUID().toString().replace("-", "")
        val firstName = "muse-stage1-a-" + UUID.randomUUID()
        val secondName = "muse-stage1-b-" + UUID.randomUUID()
        val createdProfiles = LinkedHashSet<String>()
        var firstCookieManager: CookieManager? = null
        var secondCookieManager: CookieManager? = null

        try {
            instrumentation.runOnMainSync {
                val store = ProfileStore.getInstance()
                createdProfiles += firstName
                firstCookieManager = store.getOrCreateProfile(firstName).cookieManager
                createdProfiles += secondName
                secondCookieManager = store.getOrCreateProfile(secondName).cookieManager
                firstCookieManager!!.setCookie(url, "$cookieName=first; Path=/; Secure")
                secondCookieManager!!.setCookie(url, "$cookieName=second; Path=/; Secure")
                firstCookieManager!!.flush()
                secondCookieManager!!.flush()
            }
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                assertTrue(firstCookieManager!!.getCookie(url).orEmpty().contains("$cookieName=first"))
                assertTrue(secondCookieManager!!.getCookie(url).orEmpty().contains("$cookieName=second"))
            }
        } finally {
            WebViewTestCleanup.cleanupOnMainSync(
                instrumentation = instrumentation,
                webViews = emptyList(),
                defaultCookieManager = null,
                defaultCookieMarkers = emptyList(),
                namedProfiles = createdProfiles.map { Triple(it, url, listOf(cookieName)) },
            )
        }
    }

    @Test fun destroyingAndRecreatingWebViewKeepsNamedProfileData() {
        assertTrue(
            "WebView provider must support MULTI_PROFILE for lifecycle test",
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
        )

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val url = "https://example.com/"
        val cookieName = "muse_lifecycle_" + UUID.randomUUID().toString().replace("-", "")
        val profileName = "muse-lifecycle-" + UUID.randomUUID()
        val createdProfiles = LinkedHashSet<String>()
        val activeWebViews = mutableListOf<WebView>()
        var profileCookieManager: CookieManager? = null
        var firstWebView: WebView? = null
        var secondWebView: WebView? = null

        try {
            instrumentation.runOnMainSync {
                val store = ProfileStore.getInstance()
                createdProfiles += profileName
                val profile = store.getOrCreateProfile(profileName)
                profileCookieManager = profile.cookieManager
                firstWebView = WebView(context).also { activeWebViews += it }
                WebViewCompat.setProfile(firstWebView!!, profileName)
                firstWebView!!.loadDataWithBaseURL(
                    url,
                    "<html><body>first instance</body></html>",
                    "text/html",
                    "UTF-8",
                    null
                )
                profileCookieManager!!.setCookie(url, "$cookieName=retained; Path=/; Secure")
                profileCookieManager!!.flush()
            }
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                assertTrue(profileCookieManager!!.getCookie(url).orEmpty().contains("$cookieName=retained"))
                val retiring = firstWebView
                firstWebView = null
                if (retiring != null) {
                    activeWebViews.remove(retiring)
                    WebViewTestCleanup.destroyWebView(retiring)
                }

                secondWebView = WebView(context).also { activeWebViews += it }
                WebViewCompat.setProfile(secondWebView!!, profileName)
                secondWebView!!.loadDataWithBaseURL(
                    url,
                    "<html><body>second instance</body></html>",
                    "text/html",
                    "UTF-8",
                    null
                )
            }
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                assertTrue(
                    "Named profile data should survive WebView recreation",
                    profileCookieManager!!.getCookie(url).orEmpty().contains("$cookieName=retained")
                )
            }
        } finally {
            val remainingWebViews = LinkedHashSet<WebView>().apply {
                addAll(activeWebViews)
                firstWebView?.let { add(it) }
                secondWebView?.let { add(it) }
            }.toList()
            WebViewTestCleanup.cleanupOnMainSync(
                instrumentation = instrumentation,
                webViews = remainingWebViews,
                defaultCookieManager = null,
                defaultCookieMarkers = emptyList(),
                namedProfiles = createdProfiles.map { Triple(it, url, listOf(cookieName)) },
            )
        }
    }

    @Test fun deferredProfileDeletionQueuesAndClearsProfileData() {
        assertTrue(
            "WebView provider must support MULTI_PROFILE for deferred deletion test",
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
        )

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val url = "https://example.com/"
        val cookieName = "muse_defer_" + UUID.randomUUID().toString().replace("-", "")
        val storageKey = "muse_defer_ls_" + UUID.randomUUID().toString().replace("-", "")
        val prefsName = "muse-test-defer-" + UUID.randomUUID()
        val targetProfile = "muse-defer-target-" + UUID.randomUUID()
        val otherProfile = "muse-defer-other-" + UUID.randomUUID()
        val unusedProfile = "muse-defer-unused-" + UUID.randomUUID()
        val prefs = context.getSharedPreferences(prefsName, android.content.Context.MODE_PRIVATE)
        val drafts = Drafts()
        val createdProfiles = LinkedHashSet<String>()
        val activeWebViews = mutableListOf<WebView>()
        var defaultCookieManager: CookieManager? = null
        var otherCookieManager: CookieManager? = null
        var targetWebView: WebView? = null

        fun loadHtmlAndWait(view: WebView, html: String) {
            val loaded = java.util.concurrent.CountDownLatch(1)
            instrumentation.runOnMainSync {
                view.webViewClient = object : android.webkit.WebViewClient() {
                    override fun onPageFinished(v: WebView, pageUrl: String) {
                        loaded.countDown()
                    }
                }
                view.loadDataWithBaseURL(url, html, "text/html", "UTF-8", null)
            }
            assertTrue("Timed out waiting for WebView page load", loaded.await(15, java.util.concurrent.TimeUnit.SECONDS))
        }

        fun evalJs(view: WebView, script: String): String {
            var result = ""
            val done = java.util.concurrent.CountDownLatch(1)
            instrumentation.runOnMainSync {
                view.evaluateJavascript(script) { value ->
                    result = value.orEmpty()
                    done.countDown()
                }
            }
            assertTrue("Timed out waiting for evaluateJavascript: $script", done.await(10, java.util.concurrent.TimeUnit.SECONDS))
            return result
        }

        try {
            prefs.edit()
                .putStringSet("ids", setOf(WebViewTestCleanup.DEFAULT_PROFILE, targetProfile, otherProfile))
                .apply()

            instrumentation.runOnMainSync {
                val store = ProfileStore.getInstance()
                defaultCookieManager = CookieManager.getInstance()
                createdProfiles += targetProfile
                val target = store.getOrCreateProfile(targetProfile)
                createdProfiles += otherProfile
                otherCookieManager = store.getOrCreateProfile(otherProfile).cookieManager

                defaultCookieManager!!.setCookie(url, "$cookieName=default; Path=/; Secure")
                target.cookieManager.setCookie(url, "$cookieName=target; Path=/; Secure")
                otherCookieManager!!.setCookie(url, "$cookieName=other; Path=/; Secure")
                defaultCookieManager!!.flush()
                target.cookieManager.flush()
                otherCookieManager!!.flush()

                targetWebView = WebView(context).also { activeWebViews += it }
                WebViewCompat.setProfile(targetWebView!!, targetProfile)
                targetWebView!!.settings.javaScriptEnabled = true
                targetWebView!!.settings.domStorageEnabled = true
            }
            loadHtmlAndWait(targetWebView!!, "<html><body>seed</body></html>")
            val stored = evalJs(
                targetWebView!!,
                "(() => { localStorage.setItem('$storageKey', 'target-storage'); return localStorage.getItem('$storageKey'); })()"
            )
            assertEquals("\"target-storage\"", stored)

            instrumentation.runOnMainSync {
                val target = ProfileStore.getInstance().getProfile(targetProfile)
                assertNotNull("Expected target profile before removal", target)
                assertTrue(target!!.cookieManager.getCookie(url).orEmpty().contains("$cookieName=target"))
                assertTrue(defaultCookieManager!!.getCookie(url).orEmpty().contains("$cookieName=default"))
                assertTrue(otherCookieManager!!.getCookie(url).orEmpty().contains("$cookieName=other"))
            }

            // Part A: remove target account while its WebView is active (in-use profile).
            instrumentation.runOnMainSync {
                prefs.removeAccount(targetProfile, drafts)
            }

            assertFalse(
                "Removed account ID must leave prefs 'ids'",
                targetProfile in prefs.getStringSet("ids", emptySet()).orEmpty()
            )
            assertTrue(
                "In-use profile must be queued in 'removed-profiles' when WebView retains it",
                targetProfile in prefs.getStringSet("removed-profiles", emptySet()).orEmpty()
            )
            instrumentation.runOnMainSync {
                val store = ProfileStore.getInstance()
                assertTrue(
                    "In-use profile must remain registered rather than falsely reported deleted",
                    targetProfile in store.allProfileNames
                )
            }

            // Production cleanRemovedProfiles() calls removeAllCookies(null) asynchronously; poll up to 10s.
            val cookieDeadline = System.currentTimeMillis() + 10_000L
            var targetCookieCleared = false
            while (System.currentTimeMillis() < cookieDeadline) {
                instrumentation.runOnMainSync {
                    val profile = ProfileStore.getInstance().getProfile(targetProfile)
                    targetCookieCleared = profile != null &&
                        !profile.cookieManager.getCookie(url).orEmpty().contains("$cookieName=")
                }
                if (targetCookieCleared) break
                Thread.sleep(100)
            }
            assertTrue("Target profile cookie marker must be cleared by deferred cleanup", targetCookieCleared)

            // Reload origin and poll briefly for WebStorage.deleteAllData() to reflect in localStorage.
            val storageDeadline = System.currentTimeMillis() + 10_000L
            var targetStorageCleared = false
            while (System.currentTimeMillis() < storageDeadline) {
                loadHtmlAndWait(targetWebView!!, "<html><body>verify</body></html>")
                val value = evalJs(targetWebView!!, "localStorage.getItem('$storageKey')")
                if (value == "null") {
                    targetStorageCleared = true
                    break
                }
                Thread.sleep(150)
            }
            assertTrue("Target profile localStorage marker must be cleared by deferred cleanup", targetStorageCleared)

            instrumentation.runOnMainSync {
                assertTrue(
                    "Default profile cookie must remain untouched by deferred named-profile cleanup",
                    defaultCookieManager!!.getCookie(url).orEmpty().contains("$cookieName=default")
                )
                assertTrue(
                    "Other named profile cookie must remain untouched by deferred named-profile cleanup",
                    otherCookieManager!!.getCookie(url).orEmpty().contains("$cookieName=other")
                )
            }

            // Part B: re-running cleanRemovedProfiles() keeps retained profiles queued,
            // prunes already-absent IDs, and keeps queue state consistent for loaded profiles.
            val staleProfile = "muse-defer-stale-" + UUID.randomUUID()
            instrumentation.runOnMainSync {
                prefs.cleanRemovedProfiles()
                assertTrue(
                    "Retained profile must stay queued after cleanRemovedProfiles()",
                    targetProfile in prefs.getStringSet("removed-profiles", emptySet()).orEmpty()
                )
                assertTrue(
                    "Retained profile must still exist in ProfileStore.allProfileNames",
                    targetProfile in ProfileStore.getInstance().allProfileNames
                )

                val store = ProfileStore.getInstance()
                createdProfiles += unusedProfile
                val unused = store.getOrCreateProfile(unusedProfile)
                unused.cookieManager.setCookie(url, "$cookieName=unused; Path=/; Secure")
                unused.cookieManager.flush()
                assertTrue(unusedProfile in store.allProfileNames)
                assertFalse(staleProfile in store.allProfileNames)

                val queued = prefs.getStringSet("removed-profiles", emptySet()).orEmpty() +
                    unusedProfile + staleProfile
                prefs.edit().putStringSet("removed-profiles", queued).apply()
                prefs.cleanRemovedProfiles()

                val afterPending = prefs.getStringSet("removed-profiles", emptySet()).orEmpty()
                assertFalse(
                    "Absent profile ID must be pruned from 'removed-profiles' by cleanRemovedProfiles()",
                    staleProfile in afterPending
                )
                assertTrue(
                    "Still-retained profile must remain in 'removed-profiles' after partial cleanup",
                    targetProfile in afterPending
                )

                val unusedStillExists = unusedProfile in store.allProfileNames
                val unusedStillQueued = unusedProfile in afterPending
                assertEquals(
                    "Queue entry for unusedProfile must match whether ProfileStore still retains it " +
                        "(stillExists=$unusedStillExists, stillQueued=$unusedStillQueued)",
                    unusedStillExists,
                    unusedStillQueued
                )
                if (!unusedStillExists) {
                    assertNull(
                        "Deleted unused profile must not be returned by getProfile()",
                        store.getProfile(unusedProfile)
                    )
                }
            }
            val unusedRetained = run {
                var exists = false
                instrumentation.runOnMainSync {
                    exists = unusedProfile in ProfileStore.getInstance().allProfileNames
                }
                exists
            }
            if (unusedRetained) {
                // WebView 124 retains even getOrCreateProfile()-loaded profiles for the process lifetime;
                // verify its cookie marker was cleared rather than claiming deletion succeeded.
                val unusedCookieDeadline = System.currentTimeMillis() + 10_000L
                var unusedCookieCleared = false
                while (System.currentTimeMillis() < unusedCookieDeadline) {
                    instrumentation.runOnMainSync {
                        val profile = ProfileStore.getInstance().getProfile(unusedProfile)
                        unusedCookieCleared = profile != null &&
                            !profile.cookieManager.getCookie(url).orEmpty().contains("$cookieName=")
                    }
                    if (unusedCookieCleared) break
                    Thread.sleep(100)
                }
                assertTrue(
                    "Retained unusedProfile must have its cookie marker cleared while queued for restart",
                    unusedCookieCleared
                )
            }
        } finally {
            val remainingWebViews = LinkedHashSet<WebView>().apply {
                addAll(activeWebViews)
                targetWebView?.let { add(it) }
            }.toList()
            WebViewTestCleanup.cleanupOnMainSync(
                instrumentation = instrumentation,
                webViews = remainingWebViews,
                defaultCookieManager = defaultCookieManager,
                defaultCookieMarkers = listOf(url to cookieName),
                namedProfiles = createdProfiles.map { Triple(it, url, listOf(cookieName)) },
                extraActions = listOf(
                    "deleteTestPrefs" to { WebViewTestCleanup.deleteTestSharedPreferences(context, prefsName) }
                ),
            )
        }
    }
}
