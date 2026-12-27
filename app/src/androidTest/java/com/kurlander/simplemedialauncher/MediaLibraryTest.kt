package com.kurlander.simplemedialauncher

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.NoMatchingViewException
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.swipeLeft
import androidx.test.espresso.action.ViewActions.swipeRight
import androidx.test.espresso.assertion.ViewAssertions.doesNotExist
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.hamcrest.Matchers.allOf
import com.kurlander.simplemedialauncher.media.MediaRepository
import com.kurlander.simplemedialauncher.media.StoragePermissions
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * End-to-end instrumentation tests for M1 removable media discovery, collection isolation,
 * Media3 playback, sampled photo viewer, corrupt-file handling, and in-app Home navigation.
 * Requires synthetic fixtures seeded onto the emulator's removable virtual SD card.
 */
@RunWith(AndroidJUnit4::class)
class MediaLibraryTest {
    private lateinit var context: Context

    @Before fun preparePermissionsAndVerifyFixtures() {
        context = ApplicationProvider.getApplicationContext()
        StoragePermissions.tryAutoGrantAsDeviceOwner(context)
        val repo = MediaRepository(context)
        val movies = repo.loadCollection(Collection.MOVIES)
        assumeTrue(
            "Seed synthetic fixtures with scripts/seed-emulator-media.ps1 before running MediaLibraryTest",
            movies.items.any { it.title == "Sample Adventure" }
        )
    }

    @Test fun moviesAndYoutubeStayStrictlyIsolatedAndHandleValidAndCorruptPlayback() {
        // Movies must show Sample Adventure + Family folder, never Curated Nature (YouTube)
        val moviesIntent = Intent(context, MediaLibraryActivity::class.java)
            .putExtra(MediaLibraryActivity.EXTRA_COLLECTION, Collection.MOVIES.name)
        ActivityScenario.launch<MediaLibraryActivity>(moviesIntent).use {
            waitForText("Sample Adventure")
            onView(withText("Family")).check(matches(isDisplayed()))
            onView(withText("Curated Nature")).check(doesNotExist())

            // Open valid synthetic MP4 in Media3 player
            onView(withText("Sample Adventure")).perform(click())
            waitForId(R.id.video_player_view)
            onView(withId(R.id.btn_play_pause)).check(matches(isDisplayed()))
            onView(withId(R.id.btn_back)).perform(click())
            waitForText("Sample Adventure")

            // Open deliberately corrupt MP4 -> friendly error, no crash, direct Home return
            Thread.sleep(400)
            onView(withText("Broken Video")).perform(click())
            waitForTextRes(R.string.video_playback_error)
            onView(allOf(withText(R.string.home), isDisplayed())).perform(click())
            waitForText("YouTube")
        }

        // YouTube must show Curated Nature, never Sample Adventure (Movies)
        val ytIntent = Intent(context, MediaLibraryActivity::class.java)
            .putExtra(MediaLibraryActivity.EXTRA_COLLECTION, Collection.YOUTUBE.name)
        ActivityScenario.launch<MediaLibraryActivity>(ytIntent).use {
            waitForText("Curated Nature")
            onView(withText("Sample Adventure")).check(doesNotExist())
            onView(withId(R.id.btn_home)).perform(click())
            waitForText("Movies")
        }
    }

    @Test fun picturesBrowseSubfolderViewerNavigationAndCorruptImageHandling() {
        val picturesIntent = Intent(context, MediaLibraryActivity::class.java)
            .putExtra(MediaLibraryActivity.EXTRA_COLLECTION, Collection.PICTURES.name)
        ActivityScenario.launch<MediaLibraryActivity>(picturesIntent).use {
            waitForText("Alpha Landscape")
            onView(withText("Beta Sunset")).check(matches(isDisplayed()))
            onView(withText("Trips")).check(matches(isDisplayed()))
            onView(withText("Private Internal")).check(doesNotExist())

            // Browse into Trips subfolder and return
            onView(withText("Trips")).perform(click())
            waitForText("Mountain View")
            Thread.sleep(400)
            onView(withId(R.id.btn_back)).perform(click())
            waitForText("Alpha Landscape")

            // Open Alpha Landscape in unified swipeable viewer:
            // swipe left across Beta Sunset -> Camera Clip (.mov auto-play) -> Corrupt Photo -> swipe right back
            Thread.sleep(400)
            onView(withText("Alpha Landscape")).perform(click())
            waitForId(R.id.gallery_pager)
            onView(withId(R.id.photo_title)).check(matches(withText("Alpha Landscape")))

            Thread.sleep(300)
            onView(withId(R.id.gallery_pager)).perform(swipeLeft())
            waitForIdWithText(R.id.photo_title, "Beta Sunset")

            Thread.sleep(300)
            onView(withId(R.id.gallery_pager)).perform(swipeLeft())
            waitForIdWithText(R.id.photo_title, "Camera Clip")
            waitForDisplayedId(R.id.video_player_view)

            Thread.sleep(300)
            onView(withId(R.id.gallery_pager)).perform(swipeLeft())
            waitForIdWithText(R.id.photo_title, "Corrupt Photo")
            waitForDisplayedTextRes(R.string.photo_load_error)

            // Swipe right cleanly back onto Camera Clip, then return straight Home
            Thread.sleep(300)
            onView(withId(R.id.gallery_pager)).perform(swipeRight())
            waitForIdWithText(R.id.photo_title, "Camera Clip")

            Thread.sleep(400)
            onView(withId(R.id.btn_home)).perform(click())
            waitForText("Movies")
        }
    }

    private fun waitForText(text: String, timeoutMs: Long = 10_000L) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            try {
                onView(withText(text)).check(matches(isDisplayed()))
                return
            } catch (_: NoMatchingViewException) {
                Thread.sleep(150)
            } catch (_: AssertionError) {
                Thread.sleep(150)
            }
        }
        onView(withText(text)).check(matches(isDisplayed()))
    }

    private fun waitForTextRes(resId: Int, timeoutMs: Long = 10_000L) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            try {
                onView(withText(resId)).check(matches(isDisplayed()))
                return
            } catch (_: NoMatchingViewException) {
                Thread.sleep(150)
            } catch (_: AssertionError) {
                Thread.sleep(150)
            }
        }
        onView(withText(resId)).check(matches(isDisplayed()))
    }

    private fun waitForId(viewId: Int, timeoutMs: Long = 10_000L) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            try {
                onView(withId(viewId)).check(matches(isDisplayed()))
                return
            } catch (_: NoMatchingViewException) {
                Thread.sleep(150)
            } catch (_: AssertionError) {
                Thread.sleep(150)
            }
        }
        onView(withId(viewId)).check(matches(isDisplayed()))
    }

    private fun waitForDisplayedTextRes(resId: Int, timeoutMs: Long = 10_000L) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            try {
                onView(allOf(withText(resId), isDisplayed())).check(matches(isDisplayed()))
                return
            } catch (_: NoMatchingViewException) {
                Thread.sleep(150)
            } catch (_: AssertionError) {
                Thread.sleep(150)
            }
        }
        onView(allOf(withText(resId), isDisplayed())).check(matches(isDisplayed()))
    }

    private fun waitForDisplayedId(viewId: Int, timeoutMs: Long = 10_000L) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            try {
                onView(allOf(withId(viewId), isDisplayed())).check(matches(isDisplayed()))
                return
            } catch (_: NoMatchingViewException) {
                Thread.sleep(150)
            } catch (_: AssertionError) {
                Thread.sleep(150)
            }
        }
        onView(allOf(withId(viewId), isDisplayed())).check(matches(isDisplayed()))
    }

    private fun waitForIdWithText(viewId: Int, text: String, timeoutMs: Long = 10_000L) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            try {
                onView(withId(viewId)).check(matches(withText(text)))
                return
            } catch (_: NoMatchingViewException) {
                Thread.sleep(150)
            } catch (_: AssertionError) {
                Thread.sleep(150)
            }
        }
        onView(withId(viewId)).check(matches(withText(text)))
    }
}
