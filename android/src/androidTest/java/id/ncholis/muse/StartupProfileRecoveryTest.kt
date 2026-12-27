package id.ncholis.muse

import android.content.Context
import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.util.UUID
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Two-phase process-restart probe verifying that MainActivity.onCreate() recovers
 * deferred WebView profile deletions from the production "workspace" SharedPreferences.
 *
 * Excluded from standard connectedBetaAndroidTest runs and gated behind
 * `-e allowStartupRecoveryProbe true` so it only runs on ephemeral CI emulators:
 * 1. seedInUseDeferredProfile() — creates a unique named profile, attaches a WebView so
 *    WebView retains it, removes it via removeAccount(), confirms it stays queued in
 *    production "workspace" `removed-profiles`, and commits the probe name to disk.
 * 2. Harness force-stops `id.ncholis.muse` and launches `.MainActivity` directly.
 * 3. verifyRecoveredAfterMainActivityRestart() — does NOT call cleanRemovedProfiles();
 *    asserts that production startup already deleted the profile and removed its queue entry.
 */
@RunWith(AndroidJUnit4::class)
class StartupProfileRecoveryTest {
    private companion object {
        const val PROBE_ARG = "allowStartupRecoveryProbe"
        const val PROBE_PREFS = "muse-startup-recovery-probe"
        const val PROBE_KEY = "pending-profile"
        const val PROBE_COOKIE_KEY = "pending-cookie"
        const val WORKSPACE_PREFS = "workspace"
        const val TEST_URL = "https://example.com/"
    }

    private fun requireOptIn() {
        val allowed = InstrumentationRegistry.getArguments()
            .getString(PROBE_ARG)
            .equals("true", ignoreCase = true)
        assumeTrue(
            "Skipping startup recovery probe. Pass -e $PROBE_ARG true only on an ephemeral CI emulator.",
            allowed
        )
    }

    @Test fun seedInUseDeferredProfile() {
        requireOptIn()
        assertTrue(
            "WebView provider must support MULTI_PROFILE for startup recovery probe",
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
        )

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val profileName = "muse-recovery-" + UUID.randomUUID()
        val cookieName = "muse_recovery_" + UUID.randomUUID().toString().replace("-", "")
        val workspacePrefs = context.getSharedPreferences(WORKSPACE_PREFS, Context.MODE_PRIVATE)
        val probePrefs = context.getSharedPreferences(PROBE_PREFS, Context.MODE_PRIVATE)
        val drafts = Drafts()
        var webView: WebView? = null
        var seededSuccessfully = false

        try {
            val existingIds = workspacePrefs.getStringSet("ids", emptySet()).orEmpty()
            check(workspacePrefs.edit().putStringSet("ids", existingIds + profileName).commit()) {
                "Failed to commit seeded profile ID into workspace prefs"
            }

            instrumentation.runOnMainSync {
                val store = ProfileStore.getInstance()
                val profile = store.getOrCreateProfile(profileName)
                profile.cookieManager.setCookie(TEST_URL, "$cookieName=recovery; Path=/; Secure")
                profile.cookieManager.flush()
                webView = WebView(context)
                WebViewCompat.setProfile(webView!!, profileName)
                webView!!.loadDataWithBaseURL(TEST_URL, "<html>recovery-seed</html>", "text/html", "UTF-8", null)
            }
            instrumentation.waitForIdleSync()

            instrumentation.runOnMainSync {
                workspacePrefs.removeAccount(profileName, drafts)
            }

            val pending = workspacePrefs.getStringSet("removed-profiles", emptySet()).orEmpty()
            assertFalse(
                "Seeded profile must be removed from workspace 'ids'",
                profileName in workspacePrefs.getStringSet("ids", emptySet()).orEmpty()
            )
            assertTrue(
                "In-use profile must remain queued in workspace 'removed-profiles' prior to restart",
                profileName in pending
            )
            instrumentation.runOnMainSync {
                assertTrue(
                    "In-use profile must still exist in ProfileStore.allProfileNames prior to restart",
                    profileName in ProfileStore.getInstance().allProfileNames
                )
            }

            // Flush both SharedPreferences files synchronously before the harness force-stops the process.
            check(workspacePrefs.edit().putStringSet("removed-profiles", pending.toSet()).commit()) {
                "Failed to commit workspace removed-profiles before force-stop"
            }
            check(
                probePrefs.edit()
                    .putString(PROBE_KEY, profileName)
                    .putString(PROBE_COOKIE_KEY, cookieName)
                    .commit()
            ) {
                "Failed to commit probe metadata before force-stop"
            }
            seededSuccessfully = true
        } finally {
            if (!seededSuccessfully) {
                WebViewTestCleanup.cleanupOnMainSync(
                    instrumentation = instrumentation,
                    webViews = listOfNotNull(webView),
                    defaultCookieManager = null,
                    defaultCookieMarkers = emptyList(),
                    namedProfiles = listOf(Triple(profileName, TEST_URL, listOf(cookieName))),
                    extraActions = listOf(
                        "rollbackProbeState" to {
                            val ids = workspacePrefs.getStringSet("ids", emptySet()).orEmpty() - profileName
                            val pending = workspacePrefs.getStringSet("removed-profiles", emptySet()).orEmpty() - profileName
                            workspacePrefs.edit()
                                .putStringSet("ids", ids)
                                .putStringSet("removed-profiles", pending)
                                .commit()
                            probePrefs.edit().remove(PROBE_KEY).remove(PROBE_COOKIE_KEY).commit()
                        }
                    ),
                )
            } else {
                WebViewTestCleanup.cleanupOnMainSync(
                    instrumentation = instrumentation,
                    webViews = listOfNotNull(webView),
                    defaultCookieManager = null,
                    defaultCookieMarkers = emptyList(),
                    namedProfiles = emptyList(),
                )
            }
        }
    }

    @Test fun verifyRecoveredAfterMainActivityRestart() {
        requireOptIn()
        assertTrue(
            "WebView provider must support MULTI_PROFILE for startup recovery probe",
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
        )

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val workspacePrefs = context.getSharedPreferences(WORKSPACE_PREFS, Context.MODE_PRIVATE)
        val probePrefs = context.getSharedPreferences(PROBE_PREFS, Context.MODE_PRIVATE)
        val profileName = probePrefs.getString(PROBE_KEY, null)
        val cookieName = probePrefs.getString(PROBE_COOKIE_KEY, null)
        assertNotNull("Expected seeded profile name in $PROBE_PREFS before verification", profileName)
        assertNotNull("Expected seeded cookie name in $PROBE_PREFS before verification", cookieName)
        val target = profileName!!
        val marker = cookieName!!

        try {
            // Deliberately do NOT invoke cleanRemovedProfiles() here: MainActivity.onCreate() must have done it.
            val pending = workspacePrefs.getStringSet("removed-profiles", emptySet()).orEmpty()
            assertFalse(
                "MainActivity.onCreate() should have removed '$target' from workspace 'removed-profiles'",
                target in pending
            )
            instrumentation.runOnMainSync {
                val store = ProfileStore.getInstance()
                val namesBeforeGetProfile = store.allProfileNames.toList()
                assertFalse(
                    "MainActivity.onCreate() should have deleted '$target' from ProfileStore.allProfileNames " +
                        "(actual=$namesBeforeGetProfile)",
                    target in namesBeforeGetProfile
                )
                val maybeProfile = store.getProfile(target)
                if (maybeProfile != null) {
                    val namesAfterGetProfile = store.allProfileNames.toList()
                    val retainedCookies = maybeProfile.cookieManager.getCookie(TEST_URL).orEmpty()
                    android.util.Log.w(
                        "StartupProfileRecovery",
                        "WebView getProfile('$target') returned non-null handle despite absence from " +
                            "allProfileNames (before=$namesBeforeGetProfile, after=$namesAfterGetProfile)"
                    )
                    assertFalse(
                        "Deleted profile '$target' still retained marker cookie '$marker' after restart!",
                        retainedCookies.contains("$marker=")
                    )
                }
            }
        } finally {
            WebViewTestCleanup.cleanupOnMainSync(
                instrumentation = instrumentation,
                webViews = emptyList(),
                defaultCookieManager = null,
                defaultCookieMarkers = emptyList(),
                namedProfiles = listOf(Triple(target, TEST_URL, emptyList())),
                extraActions = listOf(
                    "clearProbeState" to {
                        val pending = workspacePrefs.getStringSet("removed-profiles", emptySet()).orEmpty() - target
                        workspacePrefs.edit().putStringSet("removed-profiles", pending).commit()
                        WebViewTestCleanup.deleteTestSharedPreferences(context, PROBE_PREFS)
                    }
                ),
            )
        }
    }
}
