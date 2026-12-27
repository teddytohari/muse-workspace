package id.ncholis.muse

import android.content.Context
import android.webkit.CookieManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewFeature
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AccountRemovalTest {
    @Test fun removingNamedAccountClearsAccountStateAndUpdatesGroupsAndDrafts() {
        assertTrue(
            "WebView provider must support MULTI_PROFILE for account removal test",
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
        )

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val prefsName = "muse-test-remove-" + UUID.randomUUID()
        val targetId = "muse-rm-target-" + UUID.randomUUID()
        val peerId = "muse-rm-peer-" + UUID.randomUUID()
        val thirdId = "muse-rm-third-" + UUID.randomUUID()
        val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val drafts = Drafts()

        try {
            prefs.edit()
                .putStringSet("ids", setOf(WebViewTestCleanup.DEFAULT_PROFILE, targetId, peerId, thirdId))
                .putString("last", targetId)
                .putString(targetId, "Target")
                .putString("tags-$targetId", "tag")
                .putBoolean("pin-$targetId", true)
                .putString("quota-$targetId", "Sisa 50%")
                .putInt("extra-$targetId", 10)
                .putString("reset-$targetId", "tomorrow")
                .putLong("time-$targetId", 12345L)
                .putBoolean("stale-$targetId", false)
                .putBoolean("unread-$targetId", true)
                .putString("avatar-$targetId", "data:image/png;base64,AA==")
                .putString("group-pair", JSONArray(listOf("Pair", targetId, peerId)).toString())
                .putString("roles-group-pair", JSONObject().put(targetId, "leader").toString())
                .putString("mode-group-pair", "auto")
                .putString("group-trio", JSONArray(listOf("Trio", targetId, peerId, thirdId)).toString())
                .putString(
                    "roles-group-trio",
                    JSONObject().put(targetId, "leader").put(peerId, "member").toString()
                )
                .apply()

            drafts.write(targetId, "main", "target draft")
            drafts.write(peerId, "main", "peer draft")
            drafts.pending = targetId to "context"

            instrumentation.runOnMainSync {
                prefs.removeAccount(targetId, drafts)
            }

            val remainingIds = prefs.getStringSet("ids", emptySet()).orEmpty()
            assertFalse(targetId in remainingIds)
            assertTrue(WebViewTestCleanup.DEFAULT_PROFILE in remainingIds)
            assertTrue(peerId in remainingIds)
            assertTrue(thirdId in remainingIds)
            assertNull(prefs.getString("last", null))
            for (key in listOf(
                targetId,
                "tags-$targetId",
                "pin-$targetId",
                "quota-$targetId",
                "extra-$targetId",
                "reset-$targetId",
                "time-$targetId",
                "stale-$targetId",
                "unread-$targetId",
                "avatar-$targetId",
            )) {
                assertFalse("Expected metadata key removed: $key", prefs.contains(key))
            }

            assertFalse(prefs.contains("group-pair"))
            assertFalse(prefs.contains("roles-group-pair"))
            assertFalse(prefs.contains("mode-group-pair"))

            val trio = JSONArray(checkNotNull(prefs.getString("group-trio", null)))
            assertEquals("Trio", trio.getString(0))
            assertEquals(listOf(peerId, thirdId), listOf(trio.getString(1), trio.getString(2)))
            val trioRoles = JSONObject(checkNotNull(prefs.getString("roles-group-trio", null)))
            assertFalse(trioRoles.has(targetId))
            assertEquals("member", trioRoles.getString(peerId))

            assertEquals("", drafts.read(targetId, "main"))
            assertNull(drafts.pending)
            assertEquals("peer draft", drafts.read(peerId, "main"))
        } finally {
            WebViewTestCleanup.cleanupOnMainSync(
                instrumentation = instrumentation,
                webViews = emptyList(),
                defaultCookieManager = null,
                defaultCookieMarkers = emptyList(),
                namedProfiles = listOf(targetId, peerId, thirdId).map {
                    Triple(it, "https://example.com/", emptyList())
                },
                extraActions = listOf(
                    "deleteTestPrefs" to { WebViewTestCleanup.deleteTestSharedPreferences(context, prefsName) }
                ),
            )
        }
    }

    @Test fun removingNamedAccountPreservesDefaultAndOtherNamedProfileCookies() {
        assertTrue(
            "WebView provider must support MULTI_PROFILE for account removal cookie test",
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
        )

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val url = "https://example.com/"
        val cookieName = "muse_rm_cookie_" + UUID.randomUUID().toString().replace("-", "")
        val prefsName = "muse-test-rm-cookies-" + UUID.randomUUID()
        val removedId = "muse-rm-gone-" + UUID.randomUUID()
        val keptId = "muse-rm-kept-" + UUID.randomUUID()
        val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val drafts = Drafts()
        val createdProfiles = LinkedHashSet<String>()
        var defaultCookieManager: CookieManager? = null
        var keptCookieManager: CookieManager? = null

        try {
            prefs.edit()
                .putStringSet("ids", setOf(WebViewTestCleanup.DEFAULT_PROFILE, removedId, keptId))
                .apply()

            instrumentation.runOnMainSync {
                val store = ProfileStore.getInstance()
                defaultCookieManager = CookieManager.getInstance()
                createdProfiles += removedId
                val removedCookieManager = store.getOrCreateProfile(removedId).cookieManager
                createdProfiles += keptId
                keptCookieManager = store.getOrCreateProfile(keptId).cookieManager

                defaultCookieManager!!.setCookie(url, "$cookieName=default; Path=/; Secure")
                removedCookieManager.setCookie(url, "$cookieName=removed; Path=/; Secure")
                keptCookieManager!!.setCookie(url, "$cookieName=kept; Path=/; Secure")
                defaultCookieManager!!.flush()
                removedCookieManager.flush()
                keptCookieManager!!.flush()
            }
            instrumentation.waitForIdleSync()

            instrumentation.runOnMainSync {
                prefs.removeAccount(removedId, drafts)
            }
            instrumentation.waitForIdleSync()

            val remainingIds = prefs.getStringSet("ids", emptySet()).orEmpty()
            assertFalse(removedId in remainingIds)
            assertTrue(keptId in remainingIds)
            assertTrue(WebViewTestCleanup.DEFAULT_PROFILE in remainingIds)

            instrumentation.runOnMainSync {
                assertTrue(
                    "Default profile cookie must remain untouched when removing a named account",
                    defaultCookieManager!!.getCookie(url).orEmpty().contains("$cookieName=default")
                )
                assertTrue(
                    "Other named profile cookie must remain untouched when removing a named account",
                    keptCookieManager!!.getCookie(url).orEmpty().contains("$cookieName=kept")
                )
                val store = ProfileStore.getInstance()
                if (removedId in store.allProfileNames) {
                    assertTrue(
                        "If WebView defers deleting the profile record, it must remain queued in removed-profiles",
                        removedId in prefs.getStringSet("removed-profiles", emptySet()).orEmpty()
                    )
                }
            }
        } finally {
            WebViewTestCleanup.cleanupOnMainSync(
                instrumentation = instrumentation,
                webViews = emptyList(),
                defaultCookieManager = defaultCookieManager,
                defaultCookieMarkers = listOf(url to cookieName),
                namedProfiles = createdProfiles.map { Triple(it, url, listOf(cookieName)) },
                extraActions = listOf(
                    "deleteTestPrefs" to { WebViewTestCleanup.deleteTestSharedPreferences(context, prefsName) }
                ),
            )
        }
    }

    @Test fun removingDefaultAccountClearsDefaultProfileCookiesWithoutClearingNamedProfile() {
        // Explicit opt-in gate: removing the default account invokes global CookieManager.removeAllCookies
        // and WebStorage.deleteAllData in production code (Accounts.kt). Never run unless the caller
        // explicitly opts in on a disposable/ephemeral emulator.
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(
            "Skipping destructive default-account removal test. Pass -e ${WebViewTestCleanup.DESTRUCTIVE_DEFAULT_PROFILE_ARG} true only on an ephemeral CI emulator.",
            WebViewTestCleanup.isDestructiveDefaultProfileTestAllowed(args)
        )

        assertTrue(
            "WebView provider must support MULTI_PROFILE for default-account removal test",
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
        )

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val url = "https://example.com/"
        val cookieName = "muse_rm_default_" + UUID.randomUUID().toString().replace("-", "")
        val prefsName = "muse-test-rm-default-" + UUID.randomUUID()
        val namedId = "muse-rm-named-" + UUID.randomUUID()
        val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val drafts = Drafts()
        val createdProfiles = LinkedHashSet<String>()
        var defaultCookieManager: CookieManager? = null
        var namedCookieManager: CookieManager? = null

        try {
            prefs.edit()
                .putStringSet("ids", setOf(WebViewTestCleanup.DEFAULT_PROFILE, namedId))
                .apply()
            drafts.write(WebViewTestCleanup.DEFAULT_PROFILE, "main", "default draft")
            drafts.write(namedId, "main", "named draft")

            instrumentation.runOnMainSync {
                val store = ProfileStore.getInstance()
                defaultCookieManager = CookieManager.getInstance()
                createdProfiles += namedId
                namedCookieManager = store.getOrCreateProfile(namedId).cookieManager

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

            instrumentation.runOnMainSync {
                prefs.removeAccount(WebViewTestCleanup.DEFAULT_PROFILE, drafts)
            }

            // Accounts.removeAccount("default") calls removeAllCookies(null) asynchronously; poll up to 10s.
            val deadline = System.currentTimeMillis() + 10_000L
            var defaultCookieCleared = false
            while (System.currentTimeMillis() < deadline) {
                instrumentation.runOnMainSync {
                    defaultCookieCleared = !defaultCookieManager!!.getCookie(url).orEmpty().contains("$cookieName=")
                }
                if (defaultCookieCleared) break
                Thread.sleep(100)
            }

            val remainingIds = prefs.getStringSet("ids", emptySet()).orEmpty()
            assertFalse(WebViewTestCleanup.DEFAULT_PROFILE in remainingIds)
            assertTrue(namedId in remainingIds)
            assertEquals("", drafts.read(WebViewTestCleanup.DEFAULT_PROFILE, "main"))
            assertEquals("named draft", drafts.read(namedId, "main"))
            assertTrue("Default account cookie marker should be cleared by removeAccount(\"default\")", defaultCookieCleared)
            instrumentation.runOnMainSync {
                assertTrue(
                    "Named profile cookie must survive removeAccount(\"default\")",
                    namedCookieManager!!.getCookie(url).orEmpty().contains("$cookieName=named")
                )
            }
        } finally {
            WebViewTestCleanup.cleanupOnMainSync(
                instrumentation = instrumentation,
                webViews = emptyList(),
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
