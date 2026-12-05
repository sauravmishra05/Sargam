/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import androidx.core.net.toUri
import androidx.media3.common.MediaMetadata
import androidx.test.core.app.ApplicationProvider
import coil3.BitmapImage
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.memory.MemoryCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.IOException

@OptIn(DelicateCoilApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CoilBitmapLoaderTest {
    private lateinit var context: Context
    private lateinit var scope: CoroutineScope
    private lateinit var memoryCache: MemoryCache
    private val createdBitmaps = mutableListOf<Bitmap>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        memoryCache = MemoryCache.Builder()
            .maxSizeBytes(16L * 1024L * 1024L)
            .build()
    }

    @After
    fun tearDown() {
        SingletonImageLoader.reset()
        scope.cancel()
        createdBitmaps.forEach { bitmap ->
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
        createdBitmaps.clear()
    }

    private fun installImageLoader(
        provider: (String) -> ImageFetchResult,
    ) {
        val loader = ImageLoader.Builder(context)
            .memoryCache { memoryCache }
            .components {
                add(
                    Fetcher.Factory<coil3.Uri> { data, _, _ ->
                        Fetcher { provider(data.toString()) }
                    },
                )
            }
            .build()
        SingletonImageLoader.setUnsafe(loader)
    }

    private fun trackBitmap(width: Int, height: Int, color: Int): Bitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            eraseColor(color)
            createdBitmaps += this
        }

    @Test
    fun `loadBitmap with matching 512x512 cached bitmap returns independent copy without recycling Coil cache bitmap`() {
        val uri = "https://example.com/art_512.jpg"
        val sourceBitmap = trackBitmap(512, 512, Color.RED)
        installImageLoader {
            ImageFetchResult(
                image = sourceBitmap.asImage(shareable = true),
                isSampled = false,
                dataSource = DataSource.NETWORK,
            )
        }

        val bitmapLoader = CoilBitmapLoader(context, scope)
        val returned = bitmapLoader.loadBitmap(uri.toUri()).get()
        createdBitmaps += returned

        assertFalse(returned.isRecycled)
        assertEquals(512, returned.width)
        assertEquals(512, returned.height)
        assertEquals(Color.RED, returned.getPixel(256, 256))
        assertNotSame(sourceBitmap, returned)

        // Coil's cached BitmapImage must still hold the live, unrecycled bitmap.
        assertFalse(sourceBitmap.isRecycled)
        val cached = memoryCache[MemoryCache.Key(uri)]?.image as? BitmapImage
        assertNotNull(cached)
        assertSame(sourceBitmap, cached!!.bitmap)
        assertFalse(cached.bitmap.isRecycled)

        // Even if Media3 later recycles the copy it owns, Coil's cached bitmap remains drawable.
        returned.recycle()
        assertFalse(cached.bitmap.isRecycled)
        val drawTarget = trackBitmap(512, 512, Color.TRANSPARENT)
        Canvas(drawTarget).drawBitmap(cached.bitmap, 0f, 0f, null)
        assertEquals(Color.RED, drawTarget.getPixel(256, 256))
    }

    @Test
    fun `loadBitmap scales down oversized images while preserving aspect ratio and source validity`() {
        val landscapeUri = "https://example.com/landscape.jpg"
        val portraitUri = "https://example.com/portrait.jpg"
        val landscapeSource = trackBitmap(1024, 512, Color.BLUE)
        val portraitSource = trackBitmap(512, 1024, Color.GREEN)

        installImageLoader { url ->
            val src = if (url == landscapeUri) landscapeSource else portraitSource
            ImageFetchResult(
                image = src.asImage(shareable = true),
                isSampled = false,
                dataSource = DataSource.NETWORK,
            )
        }

        val bitmapLoader = CoilBitmapLoader(context, scope)

        val landscapeResult = bitmapLoader.loadBitmap(landscapeUri.toUri()).get()
        createdBitmaps += landscapeResult
        assertFalse(landscapeResult.isRecycled)
        assertEquals(512, landscapeResult.width)
        assertEquals(256, landscapeResult.height)
        assertEquals(Color.BLUE, landscapeResult.getPixel(256, 128))
        assertFalse(landscapeSource.isRecycled)

        val portraitResult = bitmapLoader.loadBitmap(portraitUri.toUri()).get()
        createdBitmaps += portraitResult
        assertFalse(portraitResult.isRecycled)
        assertEquals(256, portraitResult.width)
        assertEquals(512, portraitResult.height)
        assertEquals(Color.GREEN, portraitResult.getPixel(128, 256))
        assertFalse(portraitSource.isRecycled)
    }

    @Test
    fun `loadBitmap hits Coil memory cache repeatedly without recycling cached bitmap`() {
        val uri = "https://example.com/repeated.jpg"
        val sourceBitmap = trackBitmap(512, 512, Color.MAGENTA)
        var fetchCount = 0

        installImageLoader {
            fetchCount++
            ImageFetchResult(
                image = sourceBitmap.asImage(shareable = true),
                isSampled = false,
                dataSource = DataSource.NETWORK,
            )
        }

        val bitmapLoader = CoilBitmapLoader(context, scope)

        val first = bitmapLoader.loadBitmap(uri.toUri()).get()
        val second = bitmapLoader.loadBitmap(uri.toUri()).get()
        val third = bitmapLoader.loadBitmap(uri.toUri()).get()
        createdBitmaps += listOf(first, second, third)

        assertEquals(1, fetchCount)
        assertFalse(sourceBitmap.isRecycled)
        listOf(first, second, third).forEach { result ->
            assertFalse(result.isRecycled)
            assertNotSame(sourceBitmap, result)
            assertEquals(Color.MAGENTA, result.getPixel(100, 100))
        }
    }

    @Test
    fun `loadBitmap supports artwork replacement and subsequent reload from cache`() {
        val uriA = "https://example.com/track_a.jpg"
        val uriB = "https://example.com/track_b.jpg"
        val bitmapA = trackBitmap(512, 512, Color.CYAN)
        val bitmapB = trackBitmap(300, 300, Color.YELLOW)

        installImageLoader { url ->
            val src = if (url == uriA) bitmapA else bitmapB
            ImageFetchResult(
                image = src.asImage(shareable = true),
                isSampled = false,
                dataSource = DataSource.NETWORK,
            )
        }

        val bitmapLoader = CoilBitmapLoader(context, scope)

        val loadedA1 = bitmapLoader.loadBitmap(uriA.toUri()).get()
        val loadedB = bitmapLoader.loadBitmap(uriB.toUri()).get()
        val loadedA2 = bitmapLoader.loadBitmap(uriA.toUri()).get()
        createdBitmaps += listOf(loadedA1, loadedB, loadedA2)

        assertFalse(bitmapA.isRecycled)
        assertFalse(bitmapB.isRecycled)
        assertEquals(Color.CYAN, loadedA1.getPixel(10, 10))
        assertEquals(300, loadedB.width)
        assertEquals(300, loadedB.height)
        assertEquals(Color.YELLOW, loadedB.getPixel(10, 10))
        assertEquals(Color.CYAN, loadedA2.getPixel(10, 10))
        assertNotSame(loadedA1, loadedA2)
    }

    @Test
    fun `loadBitmap returns fallback bitmap on ErrorResult, exception, and recycled source`() {
        val errorUri = "https://example.com/error.jpg"
        val exceptionUri = "https://example.com/throws.jpg"
        val recycledUri = "https://example.com/recycled.jpg"

        val alreadyRecycled = trackBitmap(512, 512, Color.GRAY).apply { recycle() }

        installImageLoader { url ->
            when (url) {
                errorUri -> throw IOException("network error")
                exceptionUri -> throw IllegalStateException("unexpected failure")
                else -> ImageFetchResult(
                    image = alreadyRecycled.asImage(shareable = false),
                    isSampled = false,
                    dataSource = DataSource.NETWORK,
                )
            }
        }

        val bitmapLoader = CoilBitmapLoader(context, scope)

        val onErrorResult = bitmapLoader.loadBitmap(errorUri.toUri()).get()
        val onException = bitmapLoader.loadBitmap(exceptionUri.toUri()).get()
        val onRecycledSource = bitmapLoader.loadBitmap(recycledUri.toUri()).get()
        createdBitmaps += listOf(onErrorResult, onException, onRecycledSource)

        listOf(onErrorResult, onException, onRecycledSource).forEach { fallback ->
            assertFalse(fallback.isRecycled)
            assertEquals(64, fallback.width)
            assertEquals(64, fallback.height)
        }
    }

    @Test
    fun `decodeBitmap returns independent bitmap for valid data and fallback for invalid bytes`() {
        val source = trackBitmap(256, 256, Color.DKGRAY)
        val encoded = ByteArrayOutputStream().use { baos ->
            assertTrue(source.compress(Bitmap.CompressFormat.PNG, 100, baos))
            baos.toByteArray()
        }

        val bitmapLoader = CoilBitmapLoader(context, scope)

        val decoded = bitmapLoader.decodeBitmap(encoded).get()
        createdBitmaps += decoded
        assertFalse(decoded.isRecycled)
        assertEquals(256, decoded.width)
        assertEquals(256, decoded.height)
        assertEquals(Color.DKGRAY, decoded.getPixel(128, 128))

        val fallback = bitmapLoader.decodeBitmap(byteArrayOf(1, 2, 3, 4)).get()
        createdBitmaps += fallback
        assertFalse(fallback.isRecycled)
        assertEquals(64, fallback.width)
        assertEquals(64, fallback.height)
    }

    @Test
    fun `loadBitmapFromMetadata resolves artworkData, artworkUri, extras artwork_uri, and null`() {
        val uri = "https://example.com/meta.jpg"
        val sourceBitmap = trackBitmap(128, 128, Color.WHITE)
        installImageLoader {
            ImageFetchResult(
                image = sourceBitmap.asImage(shareable = true),
                isSampled = false,
                dataSource = DataSource.NETWORK,
            )
        }

        val bitmapLoader = CoilBitmapLoader(context, scope)

        val fromUri = bitmapLoader.loadBitmapFromMetadata(
            MediaMetadata.Builder().setArtworkUri(Uri.parse(uri)).build(),
        )?.get()
        assertNotNull(fromUri)
        createdBitmaps += fromUri!!
        assertFalse(fromUri.isRecycled)
        assertEquals(Color.WHITE, fromUri.getPixel(64, 64))

        val fromExtra = bitmapLoader.loadBitmapFromMetadata(
            MediaMetadata.Builder()
                .setExtras(Bundle().apply { putString("artwork_uri", uri) })
                .build(),
        )?.get()
        assertNotNull(fromExtra)
        createdBitmaps += fromExtra!!
        assertFalse(fromExtra.isRecycled)
        assertEquals(Color.WHITE, fromExtra.getPixel(64, 64))

        val empty = bitmapLoader.loadBitmapFromMetadata(MediaMetadata.Builder().build())
        assertNull(empty)
    }
}
