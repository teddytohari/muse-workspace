package id.ncholis.muse

import android.app.Instrumentation
import android.content.Context
import android.util.Log
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebView
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewFeature

/**
 * Shared fault-tolerant cleanup helpers for Android instrumentation tests.
 *
 * Design guarantees:
 * - Never calls removeAllCookies() or WebStorage.deleteAllData() on the default profile.
 * - Guards every cleanup operation independently so one failure cannot block cleanup of
 *   other WebViews, cookies, storage, or profiles.
 * - Tolerates deferred profile-record deletion (WebView may retain a profile name until
 *   the process restarts).
 */
internal object WebViewTestCleanup {
    private const val TAG = "WebViewTestCleanup"
    const val DEFAULT_PROFILE = "default"
    const val DESTRUCTIVE_DEFAULT_PROFILE_ARG = "allowDestructiveDefaultProfileTests"

    fun isDestructiveDefaultProfileTestAllowed(args: android.os.Bundle): Boolean =
        args.getString(DESTRUCTIVE_DEFAULT_PROFILE_ARG).equals("true", ignoreCase = true)

    fun runAll(actions: List<Pair<String, () -> Unit>>) {
        for ((label, action) in actions) {
            runCatching(action).onFailure { error ->
                Log.w(TAG, "Cleanup step failed ($label): ${error.message}", error)
            }
        }
    }

    fun expireCookie(cookieManager: CookieManager?, url: String, cookieName: String) {
        if (cookieManager == null) return
        runAll(
            listOf(
                "expire:$cookieName" to {
                    cookieManager.setCookie(url, "$cookieName=; Max-Age=0; Path=/; Secure")
                },
                "flush:$cookieName" to {
                    cookieManager.flush()
                },
            )
        )
    }

    fun destroyWebView(webView: WebView?) {
        if (webView == null) return
        runAll(
            listOf(
                "stopLoading" to { webView.stopLoading() },
                "loadBlank" to { webView.loadUrl("about:blank") },
                "removeFromParent" to { (webView.parent as? ViewGroup)?.removeView(webView) },
                "destroy" to { webView.destroy() },
            )
        )
    }

    /**
     * Cleans a unique test-owned named profile. Refuses to operate on the default profile.
     * Clears test marker cookies, clears the named profile's own cookie/WebStorage stores,
     * and attempts ProfileStore.deleteProfile without failing if WebView defers record removal.
     */
    fun cleanupNamedProfile(
        profileName: String,
        url: String,
        cookieNames: Collection<String> = emptyList(),
    ) {
        require(profileName != DEFAULT_PROFILE) {
            "Refusing to run named-profile cleanup against the default profile"
        }
        val store = runCatching {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                ProfileStore.getInstance()
            } else {
                null
            }
        }.onFailure { error ->
            Log.w(TAG, "Could not access ProfileStore during cleanup ($profileName): ${error.message}", error)
        }.getOrNull() ?: return

        val profile = runCatching { store.getProfile(profileName) }
            .onFailure { error ->
                Log.w(TAG, "Could not load profile during cleanup ($profileName): ${error.message}", error)
            }
            .getOrNull()

        val steps = mutableListOf<Pair<String, () -> Unit>>()
        if (profile != null) {
            val cookieManager = runCatching { profile.cookieManager }.getOrNull()
            for (cookieName in cookieNames) {
                steps += "expire:$profileName:$cookieName" to {
                    cookieManager?.setCookie(url, "$cookieName=; Max-Age=0; Path=/; Secure")
                }
            }
            if (cookieManager != null) {
                steps += "removeAllCookies:$profileName" to { cookieManager.removeAllCookies(null) }
                steps += "flush:$profileName" to { cookieManager.flush() }
            }
            steps += "deleteWebStorage:$profileName" to { profile.webStorage.deleteAllData() }
        }
        steps += "deleteProfile:$profileName" to {
            val deleted = store.deleteProfile(profileName)
            if (!deleted) {
                Log.i(TAG, "Profile record retained by WebView until process restart: $profileName")
            }
        }
        runAll(steps)
    }

    /**
     * Runs cleanup on the main thread for all tracked WebViews first, then default-profile
     * marker cookies, then unique test-owned named profiles. Each item is isolated so a
     * failure in one item never blocks cleanup of the remaining items.
     */
    fun cleanupOnMainSync(
        instrumentation: Instrumentation,
        webViews: List<WebView>,
        defaultCookieManager: CookieManager?,
        defaultCookieMarkers: List<Pair<String, String>>,
        namedProfiles: List<Triple<String, String, List<String>>>,
        extraActions: List<Pair<String, () -> Unit>> = emptyList(),
    ) {
        val mainActions = mutableListOf<Pair<String, () -> Unit>>()
        webViews.forEachIndexed { index, webView ->
            mainActions += "destroyWebView[$index]" to { destroyWebView(webView) }
        }
        defaultCookieMarkers.forEach { (url, cookieName) ->
            mainActions += "expireDefaultCookie:$cookieName" to {
                expireCookie(defaultCookieManager, url, cookieName)
            }
        }
        namedProfiles.forEach { (profileName, url, cookieNames) ->
            mainActions += "cleanupNamedProfile:$profileName" to {
                cleanupNamedProfile(profileName, url, cookieNames)
            }
        }
        mainActions += extraActions

        runCatching {
            instrumentation.runOnMainSync {
                runAll(mainActions)
            }
        }.onFailure { error ->
            Log.w(TAG, "Main-thread cleanup dispatch failed: ${error.message}", error)
        }
    }

    fun deleteTestSharedPreferences(context: Context, prefsName: String) {
        require(prefsName != "workspace") {
            "Refusing to delete production workspace SharedPreferences"
        }
        runCatching {
            context.deleteSharedPreferences(prefsName)
        }.onFailure { error ->
            Log.w(TAG, "Failed to delete test SharedPreferences ($prefsName): ${error.message}", error)
        }
    }
}
