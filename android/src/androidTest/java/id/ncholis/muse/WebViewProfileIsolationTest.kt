package id.ncholis.muse

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewFeature
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WebViewProfileIsolationTest {
    @Test fun clearingDefaultProfileDoesNotClearNamedProfileCookies() {
        assertTrue("WebView provider must support MULTI_PROFILE for this isolation test",
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE))

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val url = "https://example.com/"
        val cookieName = "muse_stage1_" + UUID.randomUUID().toString().replace("-", "")
        val profileName = "muse-stage1-" + UUID.randomUUID()
        var namedCookieManager: CookieManager? = null
        var defaultCookieManager: CookieManager? = null
        var store: ProfileStore? = null

        instrumentation.runOnMainSync {
            store = ProfileStore.getInstance()
            namedCookieManager = store!!.getOrCreateProfile(profileName).cookieManager
            defaultCookieManager = CookieManager.getInstance()
        }

        try {
            instrumentation.runOnMainSync {
                defaultCookieManager!!.setCookie(url, "$cookieName=default; Path=/; Secure")
                namedCookieManager!!.setCookie(url, "$cookieName=named; Path=/; Secure")
                defaultCookieManager!!.flush()
                namedCookieManager!!.flush()
            }
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                assertTrue(defaultCookieManager!!.getCookie(url).orEmpty().contains("$cookieName=default"))
                assertTrue(namedCookieManager!!.getCookie(url).orEmpty().contains("$cookieName=named"))
            }

            val cleared = CountDownLatch(1)
            instrumentation.runOnMainSync {
                defaultCookieManager!!.removeAllCookies { cleared.countDown() }
                WebStorage.getInstance().deleteAllData()
            }
            assertTrue("Default cookie cleanup timed out", cleared.await(10, TimeUnit.SECONDS))
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                assertFalse(defaultCookieManager!!.getCookie(url).orEmpty().contains(cookieName))
                assertTrue("Named profile cookie was affected by default-profile cleanup",
                    namedCookieManager!!.getCookie(url).orEmpty().contains("$cookieName=named"))
            }
        } finally {
            instrumentation.runOnMainSync {
                defaultCookieManager?.setCookie(url, "$cookieName=; Max-Age=0; Path=/; Secure")
                namedCookieManager?.setCookie(url, "$cookieName=; Max-Age=0; Path=/; Secure")
                namedCookieManager?.flush()
                store?.deleteProfile(profileName)
            }
        }
    }

    @Test fun namedProfilesKeepIndependentCookieStores() {
        assumeTrue("WebView provider does not support MULTI_PROFILE",
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE))

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val url = "https://example.com/"
        val cookieName = "muse_stage1_" + UUID.randomUUID().toString().replace("-", "")
        val firstName = "muse-stage1-a-" + UUID.randomUUID()
        val secondName = "muse-stage1-b-" + UUID.randomUUID()
        val store = arrayOfNulls<ProfileStore>(1)
        val first = arrayOfNulls<CookieManager>(1)
        val second = arrayOfNulls<CookieManager>(1)

        instrumentation.runOnMainSync {
            store[0] = ProfileStore.getInstance()
            first[0] = store[0]!!.getOrCreateProfile(firstName).cookieManager
            second[0] = store[0]!!.getOrCreateProfile(secondName).cookieManager
            first[0]!!.setCookie(url, "$cookieName=first; Path=/; Secure")
            second[0]!!.setCookie(url, "$cookieName=second; Path=/; Secure")
            first[0]!!.flush()
            second[0]!!.flush()
        }
        try {
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                assertTrue(first[0]!!.getCookie(url).orEmpty().contains("$cookieName=first"))
                assertTrue(second[0]!!.getCookie(url).orEmpty().contains("$cookieName=second"))
            }
        } finally {
            instrumentation.runOnMainSync {
                first[0]?.setCookie(url, "$cookieName=; Max-Age=0; Path=/; Secure")
                second[0]?.setCookie(url, "$cookieName=; Max-Age=0; Path=/; Secure")
                store[0]?.deleteProfile(firstName)
                store[0]?.deleteProfile(secondName)
            }
        }
    }

    @Test fun destroyingAndRecreatingWebViewKeepsNamedProfileData() {
        assertTrue("WebView provider must support MULTI_PROFILE for lifecycle test",
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE))

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val url = "https://example.com/"
        val cookieName = "muse_lifecycle_" + UUID.randomUUID().toString().replace("-", "")
        val profileName = "muse-lifecycle-" + UUID.randomUUID()
        val store = ProfileStore.getInstance()
        val profile = store.getOrCreateProfile(profileName)
        var firstWebView: WebView? = null
        var secondWebView: WebView? = null

        try {
            instrumentation.runOnMainSync {
                firstWebView = WebView(context)
                WebViewCompat.setProfile(firstWebView!!, profileName)
                firstWebView!!.loadDataWithBaseURL(url, "<html><body>first instance</body></html>",
                    "text/html", "UTF-8", null)
                profile.cookieManager.setCookie(url, "$cookieName=retained; Path=/; Secure")
                profile.cookieManager.flush()
            }
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                assertTrue(profile.cookieManager.getCookie(url).orEmpty().contains("$cookieName=retained"))
                firstWebView!!.stopLoading()
                firstWebView!!.loadUrl("about:blank")
                firstWebView!!.destroy()
                firstWebView = null

                secondWebView = WebView(context)
                WebViewCompat.setProfile(secondWebView!!, profileName)
                secondWebView!!.loadDataWithBaseURL(url, "<html><body>second instance</body></html>",
                    "text/html", "UTF-8", null)
            }
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                assertTrue("Named profile data should survive WebView recreation",
                    profile.cookieManager.getCookie(url).orEmpty().contains("$cookieName=retained"))
            }
        } finally {
            instrumentation.runOnMainSync {
                firstWebView?.stopLoading()
                firstWebView?.destroy()
                secondWebView?.stopLoading()
                secondWebView?.loadUrl("about:blank")
                secondWebView?.destroy()
                profile.cookieManager.setCookie(url, "$cookieName=; Max-Age=0; Path=/; Secure")
                profile.cookieManager.flush()
                store.deleteProfile(profileName)
            }
        }
    }

    @Test fun deletingProfileAfterWebViewDestroyAllowsFreshProfile() {
        assertTrue("WebView provider must support MULTI_PROFILE for lifecycle test",
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE))

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val profileName = "muse-delete-" + UUID.randomUUID()
        val store = ProfileStore.getInstance()
        var webView: WebView? = null

        instrumentation.runOnMainSync {
            store.getOrCreateProfile(profileName)
            webView = WebView(context)
            WebViewCompat.setProfile(webView!!, profileName)
            webView!!.loadDataWithBaseURL("https://example.com/", "<html>lifecycle</html>",
                "text/html", "UTF-8", null)
        }
        instrumentation.waitForIdleSync()
        instrumentation.runOnMainSync {
            webView!!.stopLoading()
            webView!!.loadUrl("about:blank")
            webView!!.destroy()
            webView = null
            store.deleteProfile(profileName)
            val recreated = store.getOrCreateProfile(profileName)
            assertNotNull(recreated.cookieManager)
            store.deleteProfile(profileName)
        }
    }
}
