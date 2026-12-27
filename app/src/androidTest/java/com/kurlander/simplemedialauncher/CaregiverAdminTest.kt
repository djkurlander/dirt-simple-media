package com.kurlander.simplemedialauncher

import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.NoMatchingViewException
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CaregiverAdminTest {
    private lateinit var context: Context

    @Before @After fun resetCaregiverPrefs() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("caregiver_auth", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("policy_state", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun pinSetupRecoveryCodeAndReversibleLockTaskProof() {
        val dpm = context.getSystemService(DevicePolicyManager::class.java)
        val am = context.getSystemService(ActivityManager::class.java)
        val isDeviceOwner = dpm.isDeviceOwnerApp(context.packageName)

        ActivityScenario.launch(MainActivity::class.java).use {
            // Deliberate 5-tap entry into caregiver settings
            repeat(5) {
                onView(withId(R.id.caregiver_entry_corner)).perform(click())
            }
            waitForText(R.string.setup_pin_title)

            // Configure PIN
            onView(withId(R.id.pin_input)).perform(replaceText("246810"), closeSoftKeyboard())
            onView(withId(R.id.pin_confirm_input)).perform(replaceText("246810"), closeSoftKeyboard())
            onView(withText(R.string.save_pin)).perform(scrollTo(), click())

            // Capture one-time recovery code and confirm saved
            waitForText(R.string.recovery_code_title)
            var capturedRecoveryCode = ""
            onView(withId(R.id.recovery_code_display)).check { view, _ ->
                capturedRecoveryCode = (view as TextView).text.toString()
            }
            assertTrue("Expected formatted recovery code", capturedRecoveryCode.matches(Regex("[A-Z2-9]{4}-[A-Z2-9]{4}-[A-Z2-9]{4}")))

            onView(withId(R.id.recovery_confirm_checkbox)).perform(scrollTo(), click())
            onView(withText(R.string.continue_to_caregiver)).perform(scrollTo(), click())
            waitForText(R.string.caregiver_dashboard_title)

            if (isDeviceOwner) {
                // Enable Lock Task, verify real LOCKED state (not PINNED), then test maintenance & disable
                onView(withText(R.string.enable_lock_task)).perform(scrollTo(), click())
                waitUntil { am.lockTaskModeState == ActivityManager.LOCK_TASK_MODE_LOCKED }
                assertEquals(ActivityManager.LOCK_TASK_MODE_LOCKED, am.lockTaskModeState)

                onView(withText(R.string.enter_maintenance_15m)).perform(scrollTo(), click())
                waitUntil { am.lockTaskModeState == ActivityManager.LOCK_TASK_MODE_NONE }
                assertEquals(ActivityManager.LOCK_TASK_MODE_NONE, am.lockTaskModeState)

                onView(withText(R.string.relock_now)).perform(scrollTo(), click())
                waitUntil { am.lockTaskModeState == ActivityManager.LOCK_TASK_MODE_LOCKED }
                assertEquals(ActivityManager.LOCK_TASK_MODE_LOCKED, am.lockTaskModeState)

                onView(withText(R.string.disable_lock_task)).perform(scrollTo(), click())
                waitUntil { am.lockTaskModeState == ActivityManager.LOCK_TASK_MODE_NONE }
                assertEquals(ActivityManager.LOCK_TASK_MODE_NONE, am.lockTaskModeState)
            } else {
                onView(withText(R.string.mode_basic_unmanaged)).check(matches(isDisplayed()))
            }

            // Return Home, re-enter via 5-tap, and verify recovery code resets PIN
            onView(withText(R.string.return_to_home)).perform(scrollTo(), click())
            waitForText(R.string.movies)

            repeat(5) {
                onView(withId(R.id.caregiver_entry_corner)).perform(click())
            }
            waitForText(R.string.caregiver_login_title)
            onView(withText(R.string.use_recovery_code)).perform(scrollTo(), click())
            waitForText(R.string.recovery_login_title)

            onView(withId(R.id.recovery_code_input)).perform(replaceText(capturedRecoveryCode), closeSoftKeyboard())
            onView(withText(R.string.verify_recovery_code)).perform(scrollTo(), click())
            waitForText(R.string.change_pin_title)
            onView(withText(R.string.recovery_verified_reset_pin)).check(matches(isDisplayed()))
        }
    }

    private fun waitForText(resId: Int, timeoutMs: Long = 10_000L) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            try {
                onView(withText(resId)).check(matches(isDisplayed()))
                return
            } catch (_: NoMatchingViewException) {
                Thread.sleep(100)
            } catch (_: AssertionError) {
                Thread.sleep(100)
            }
        }
        onView(withText(resId)).check(matches(isDisplayed()))
    }

    private fun waitUntil(timeoutMs: Long = 10_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(100)
        }
    }
}
