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

    @Test fun deletingProfileAfterWebViewDestroyAllowsFreshProfile() {
        assertTrue(
            "WebView provider must support MULTI_PROFILE for lifecycle test",
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
        )

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val url = "https://example.com/"
        val cookieName = "muse_delete_" + UUID.randomUUID().toString().replace("-", "")
        val profileName = "muse-delete-" + UUID.randomUUID()
        val createdProfiles = LinkedHashSet<String>()
        val activeWebViews = mutableListOf<WebView>()
        var webView: WebView? = null

        try {
            instrumentation.runOnMainSync {
                val store = ProfileStore.getInstance()
                createdProfiles += profileName
                val profile = store.getOrCreateProfile(profileName)
                profile.cookieManager.setCookie(url, "$cookieName=before-delete; Path=/; Secure")
                profile.cookieManager.flush()
                webView = WebView(context).also { activeWebViews += it }
                WebViewCompat.setProfile(webView!!, profileName)
                webView!!.loadDataWithBaseURL(url, "<html>lifecycle</html>", "text/html", "UTF-8", null)
            }
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                val profile = ProfileStore.getInstance().getProfile(profileName)
                assertNotNull("Expected created profile '$profileName' to exist before deletion", profile)
                assertTrue(
                    "Expected marker cookie on '$profileName' before deletion",
                    profile!!.cookieManager.getCookie(url).orEmpty().contains("$cookieName=before-delete")
                )
                val retiring = webView
                webView = null
                if (retiring != null) {
                    activeWebViews.remove(retiring)
                    WebViewTestCleanup.destroyWebView(retiring)
                }
            }
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                val store = ProfileStore.getInstance()
                val deleted = try {
                    store.deleteProfile(profileName)
                } catch (e: IllegalStateException) {
                    throw AssertionError(
                        "WebView still retains profile '$profileName' after WebView.destroy(); " +
                            "deletion is deferred and cannot be verified as deleted in this process.",
                        e
                    )
                }
                assertTrue(
                    "Expected ProfileStore.deleteProfile('$profileName') to return true after WebView destroy, but returned false",
                    deleted
                )
                assertFalse(
                    "Deleted profile '$profileName' must no longer appear in ProfileStore.allProfileNames",
                    profileName in store.allProfileNames
                )
                assertNull(
                    "Deleted profile '$profileName' must not be returned by getProfile()",
                    store.getProfile(profileName)
                )

                val recreated = store.getOrCreateProfile(profileName)
                assertNotNull("Recreated profile '$profileName' must expose a CookieManager", recreated.cookieManager)
                assertTrue(
                    "Recreated profile '$profileName' must be listed in ProfileStore.allProfileNames",
                    profileName in store.allProfileNames
                )
                assertFalse(
                    "Fresh recreated profile '$profileName' must not retain cookies from deleted profile",
                    recreated.cookieManager.getCookie(url).orEmpty().contains("$cookieName=")
                )
            }
        } finally {
            val remainingWebViews = LinkedHashSet<WebView>().apply {
                addAll(activeWebViews)
                webView?.let { add(it) }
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
}
