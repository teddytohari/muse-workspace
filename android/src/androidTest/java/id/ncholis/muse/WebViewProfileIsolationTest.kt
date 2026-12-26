package id.ncholis.muse

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewFeature
import android.webkit.CookieManager
import android.webkit.WebStorage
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
}
