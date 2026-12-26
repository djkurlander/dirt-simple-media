package org.example.simplemedialauncher

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.example.simplemedialauncher.media.TapDebouncer
import org.example.simplemedialauncher.policy.DeviceComfortPrefs
import org.example.simplemedialauncher.policy.ImmersiveBarsHelper
import org.example.simplemedialauncher.policy.LockTaskController
import org.example.simplemedialauncher.policy.OperatingMode
import java.util.concurrent.Executors

/**
 * Fullscreen read-only photo viewer using ImageDecoder downsampled to display dimensions.
 * Automatically honors EXIF orientation, never holds full-resolution bitmaps in memory,
 * provides large Home/Back/Previous/Next controls, and handles corrupt images gracefully.
 */
class PhotoViewerActivity : Activity() {
    private var uris: List<String> = emptyList()
    private var titles: List<String> = emptyList()
    private var currentIndex: Int = 0
    private var loadGeneration: Int = 0

    private lateinit var lockTaskController: LockTaskController
    private lateinit var comfortPrefs: DeviceComfortPrefs
    private val decodeExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val debouncer = TapDebouncer()

    private lateinit var imageView: ImageView
    private lateinit var titleView: TextView
    private lateinit var counterView: TextView
    private lateinit var prevButton: Button
    private lateinit var nextButton: Button
    private lateinit var errorText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        uris = intent.getStringArrayListExtra(EXTRA_URIS).orEmpty()
        titles = intent.getStringArrayListExtra(EXTRA_TITLES).orEmpty()
        currentIndex = savedInstanceState?.getInt(STATE_INDEX)
            ?: intent.getIntExtra(EXTRA_INDEX, 0)
        if (uris.isNotEmpty()) {
            currentIndex = currentIndex.coerceIn(0, uris.lastIndex)
        }
        lockTaskController = LockTaskController(this)
        comfortPrefs = DeviceComfortPrefs(this)
        comfortPrefs.applyOrientation(this)

        buildLayout()
        loadCurrentPhoto()

        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT
            ) {
                finish()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        comfortPrefs.applyOrientation(this)
        lockTaskController.reconcileOnResume(this)
        ImmersiveBarsHelper.applyIfNeeded(
            this,
            isBasicUnmanagedMode = !lockTaskController.isDeviceOwner(),
            basicImmersiveEnabled = comfortPrefs.basicImmersiveEnabled()
        )
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt(STATE_INDEX, currentIndex)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        decodeExecutor.shutdownNow()
        imageView.setImageDrawable(null)
        super.onDestroy()
    }

    private fun loadCurrentPhoto() {
        updateHeaderAndButtons()
        if (uris.isEmpty()) {
            showPhotoError()
            return
        }
        val gen = ++loadGeneration
        val uriStr = uris[currentIndex]
        val dm = resources.displayMetrics
        val maxW = dm.widthPixels.coerceIn(600, 1920)
        val maxH = dm.heightPixels.coerceIn(400, 1200)

        errorText.visibility = View.GONE
        imageView.visibility = View.VISIBLE

        decodeExecutor.execute {
            val bitmap = decodeSampledBitmap(Uri.parse(uriStr), maxW, maxH)
            mainHandler.post {
                if (isFinishing || isDestroyed || gen != loadGeneration) return@post
                if (bitmap != null) {
                    errorText.visibility = View.GONE
                    imageView.visibility = View.VISIBLE
                    imageView.setImageBitmap(bitmap)
                } else {
                    showPhotoError()
                }
            }
        }
    }

    private fun decodeSampledBitmap(uri: Uri, maxW: Int, maxH: Int): Bitmap? = try {
        val source = ImageDecoder.createSource(contentResolver, uri)
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val srcW = info.size.width.coerceAtLeast(1)
            val srcH = info.size.height.coerceAtLeast(1)
            val scale = maxOf(srcW.toFloat() / maxW, srcH.toFloat() / maxH, 1f)
            decoder.setTargetSize(
                (srcW / scale).toInt().coerceAtLeast(1),
                (srcH / scale).toInt().coerceAtLeast(1)
            )
        }
    } catch (_: Exception) {
        null
    }

    private fun showPhotoError() {
        imageView.setImageDrawable(null)
        imageView.visibility = View.GONE
        errorText.visibility = View.VISIBLE
    }

    private fun updateHeaderAndButtons() {
        val title = titles.getOrNull(currentIndex).orEmpty()
        titleView.text = title
        counterView.text = if (uris.isNotEmpty()) {
            getString(R.string.photo_position_counter, currentIndex + 1, uris.size)
        } else ""
        prevButton.isEnabled = currentIndex > 0
        nextButton.isEnabled = currentIndex < uris.lastIndex
        prevButton.alpha = if (prevButton.isEnabled) 1f else 0.45f
        nextButton.alpha = if (nextButton.isEnabled) 1f else 0.45f
    }

    private fun returnToHome() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        startActivity(intent)
        finish()
    }

    private fun buildLayout() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = if (Build.VERSION.SDK_INT >= 30) {
                    insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                } else {
                    @Suppress("DEPRECATION")
                    android.graphics.Insets.of(
                        insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                        insets.systemWindowInsetRight, insets.systemWindowInsetBottom
                    )
                }
                view.setPadding(
                    dp(12) + bars.left, dp(12) + bars.top,
                    dp(12) + bars.right, dp(12) + bars.bottom
                )
                insets
            }
        }

        // Top bar: Home + Back + Title + Counter
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.rgb(16, 28, 44))
            setPadding(dp(10), dp(8), dp(12), dp(8))
        }
        val homeBtn = viewerButton(getString(R.string.home), 0xFF175EA8.toInt(), R.drawable.ic_home) {
            if (debouncer.shouldAccept(SystemClock.elapsedRealtime())) returnToHome()
        }.apply { id = R.id.btn_home }
        val backBtn = viewerButton(getString(R.string.back_folder), 0xFF34495E.toInt(), R.drawable.ic_back) {
            if (debouncer.shouldAccept(SystemClock.elapsedRealtime())) finish()
        }.apply { id = R.id.btn_back }
        titleView = TextView(this).apply {
            id = R.id.photo_title
            textSize = 22f
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(12), 0, dp(8), 0)
        }
        counterView = TextView(this).apply {
            id = R.id.photo_counter
            textSize = 18f
            setTextColor(Color.rgb(200, 215, 230))
        }
        topBar.addView(homeBtn, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, dp(8), 0) })
        topBar.addView(backBtn, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, dp(8), 0) })
        topBar.addView(titleView, LinearLayout.LayoutParams(0, -2, 1f))
        topBar.addView(counterView, LinearLayout.LayoutParams(-2, -2))
        root.addView(topBar, LinearLayout.LayoutParams(-1, -2))

        // Photo stage
        val stage = FrameLayout(this)
        imageView = ImageView(this).apply {
            id = R.id.photo_image
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = getString(R.string.pictures)
        }
        errorText = TextView(this).apply {
            id = R.id.media_error_text
            setText(R.string.photo_load_error)
            textSize = 24f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(24), dp(24), dp(24))
            visibility = View.GONE
        }
        stage.addView(imageView, FrameLayout.LayoutParams(-1, -1))
        stage.addView(errorText, FrameLayout.LayoutParams(-1, -1))
        root.addView(stage, LinearLayout.LayoutParams(-1, 0, 1f))

        // Bottom bar: large Previous and Next buttons
        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.rgb(16, 28, 44))
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        prevButton = viewerButton(getString(R.string.previous_photo), 0xFF286441.toInt()) {
            if (currentIndex > 0 && debouncer.shouldAccept(SystemClock.elapsedRealtime())) {
                currentIndex--
                loadCurrentPhoto()
            }
        }.apply { id = R.id.btn_prev_photo }
        nextButton = viewerButton(getString(R.string.next_photo), 0xFF286441.toInt()) {
            if (currentIndex < uris.lastIndex && debouncer.shouldAccept(SystemClock.elapsedRealtime())) {
                currentIndex++
                loadCurrentPhoto()
            }
        }.apply { id = R.id.btn_next_photo }
        bottomBar.addView(prevButton, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(0, 0, dp(8), 0) })
        bottomBar.addView(nextButton, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(8), 0, 0, 0) })
        root.addView(bottomBar, LinearLayout.LayoutParams(-1, -2))

        setContentView(root)
        root.requestApplyInsets()
    }

    private fun viewerButton(
        label: String,
        color: Int,
        iconRes: Int = 0,
        onClick: () -> Unit
    ) = Button(this).apply {
        text = label
        textSize = 22f
        isAllCaps = false
        setTextColor(Color.WHITE)
        backgroundTintList = ColorStateList.valueOf(color)
        minHeight = dp(68)
        setPadding(dp(18), dp(10), dp(18), dp(10))
        if (iconRes != 0) {
            compoundDrawablePadding = dp(8)
            setCompoundDrawablesRelativeWithIntrinsicBounds(iconRes, 0, 0, 0)
        }
        setOnClickListener { onClick() }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_URIS = "photo_uris"
        const val EXTRA_TITLES = "photo_titles"
        const val EXTRA_INDEX = "photo_index"
        private const val STATE_INDEX = "photo_index"
    }
}
