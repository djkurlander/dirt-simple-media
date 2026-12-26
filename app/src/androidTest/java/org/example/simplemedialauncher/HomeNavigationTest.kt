package org.example.simplemedialauncher

import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.pressBack
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HomeNavigationTest {
    @Test fun eachCollectionHasADirectHomeRoute() {
        ActivityScenario.launch(MainActivity::class.java).use {
            listOf("Movies", "Pictures", "YouTube").forEach { label ->
                onView(withText(label)).perform(click())
                onView(withText(R.string.prototype_collection)).check(matches(isDisplayed()))
                onView(withText(R.string.home)).perform(click())
                listOf("Movies", "Pictures", "YouTube").forEach { homeLabel ->
                    onView(withText(homeLabel)).check(matches(isDisplayed()))
                }
            }
        }
    }

    @Test fun collectionSurvivesRecreationAndBackReturnsHome() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            onView(withText("Pictures")).perform(click())
            scenario.recreate()
            onView(withText(R.string.prototype_collection)).check(matches(isDisplayed()))
            pressBack()
            onView(withText("Movies")).check(matches(isDisplayed()))
            onView(withText("YouTube")).check(matches(isDisplayed()))
        }
    }
}
