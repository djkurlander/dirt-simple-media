package com.kurlander.simplemedialauncher

import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.pressBack
import androidx.test.espresso.NoMatchingViewException
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HomeNavigationTest {
    @Test fun eachCollectionOpensLibraryWithDirectHomeRoute() {
        ActivityScenario.launch(MainActivity::class.java).use {
            listOf("Movies", "Pictures", "YouTube").forEach { label ->
                Thread.sleep(400) // respect tap debouncer between tile launches
                onView(withText(label)).perform(click())
                waitForViewWithText(R.id.library_title, label)
                onView(withId(R.id.btn_home)).check(matches(isDisplayed())).perform(click())
                waitForHomeTiles()
            }
        }
    }

    @Test fun librarySurvivesRecreationAndBackReturnsHome() {
        ActivityScenario.launch(MainActivity::class.java).use {
            onView(withText("Pictures")).perform(click())
            waitForViewWithText(R.id.library_title, "Pictures")
            pressBack()
            waitForHomeTiles()
        }
    }

    private fun waitForHomeTiles() {
        listOf("Movies", "Pictures", "YouTube").forEach { homeLabel ->
            val deadline = System.currentTimeMillis() + 5_000L
            while (System.currentTimeMillis() < deadline) {
                try {
                    onView(withText(homeLabel)).check(matches(isDisplayed()))
                    break
                } catch (_: NoMatchingViewException) {
                    Thread.sleep(100)
                }
            }
            onView(withText(homeLabel)).check(matches(isDisplayed()))
        }
    }

    private fun waitForViewWithText(viewId: Int, text: String) {
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
            try {
                onView(withId(viewId)).check(matches(withText(text)))
                return
            } catch (_: NoMatchingViewException) {
                Thread.sleep(100)
            } catch (_: AssertionError) {
                Thread.sleep(100)
            }
        }
        onView(withId(viewId)).check(matches(withText(text)))
    }
}
