package com.metrolist.music.ui.utils

import org.junit.Assert.assertEquals
import org.junit.Test

class YouTubeUtilsTest {

    @Test
    fun `lh3 googleusercontent is rewritten to the requested size`() {
        val url = "https://lh3.googleusercontent.com/abc=w120-h120-l90-rj"
        assertEquals(
            "https://lh3.googleusercontent.com/abc=w544-h544-l90-rj",
            url.resize(544, 544),
        )
    }

    @Test
    fun `yt3 googleusercontent is rewritten too (YouTube migrated host - fixes the blurry player)`() {
        // YT moved album art to yt3.googleusercontent.com and serves a ~60px thumbnail; without
        // matching this host, resize() would no-op and the player upscales the 60px image → blur.
        val url = "https://yt3.googleusercontent.com/_zDuDZFnSKmuQwDX=w60-h60-l90-rj"
        assertEquals(
            "https://yt3.googleusercontent.com/_zDuDZFnSKmuQwDX=w544-h544-l90-rj",
            url.resize(544, 544),
        )
    }

    @Test
    fun `i_ytimg url is upgraded to maxresdefault when requesting large size`() {
        val url = "https://i.ytimg.com/vi/abc/hqdefault.jpg?sqp=-oaymwE"
        assertEquals(
            "https://i.ytimg.com/vi/abc/maxresdefault.jpg?sqp=-oaymwE",
            url.resize(544, 544),
        )
    }

    @Test
    fun `null dimensions return the url unchanged`() {
        val url = "https://yt3.googleusercontent.com/abc=w60-h60-l90-rj"
        assertEquals(url, url.resize())
    }

    @Test
    fun `ggpht avatar uses w-h-p format when both dimensions requested`() {
        val url = "https://yt3.ggpht.com/abc=s88"
        assertEquals(
            "https://yt3.ggpht.com/abc=w544-h544-p-l90-rj",
            url.resize(544, 544),
        )
    }

    @Test
    fun `third party url containing equals-s parameter remains unchanged`() {
        val lastFmUrl = "https://lastfm.freetls.fastly.net/i/u/300x300/abc.jpg?token=s88"
        assertEquals(lastFmUrl, lastFmUrl.resize(544, 544))

        val spotifyUrl = "https://i.scdn.co/image/ab67616d0000b273abc?id=s88"
        assertEquals(spotifyUrl, spotifyUrl.resize(544, 544))
    }

    @Test
    fun `lh4 and yt4 Google image URLs resize correctly`() {
        val lh4Url = "https://lh4.googleusercontent.com/abc=w120-h120-l90-rj"
        assertEquals(
            "https://lh4.googleusercontent.com/abc=w544-h544-l90-rj",
            lh4Url.resize(544, 544),
        )

        val yt4Url = "https://yt4.googleusercontent.com/abc=w60-h60-l90-rj"
        assertEquals(
            "https://yt4.googleusercontent.com/abc=w544-h544-l90-rj",
            yt4Url.resize(544, 544),
        )
    }

    @Test
    fun `play-lh Google image URL is supported`() {
        val playLhUrl = "https://play-lh.googleusercontent.com/abc=w120-h120-l90-rj"
        assertEquals(
            "https://play-lh.googleusercontent.com/abc=w544-h544-l90-rj",
            playLhUrl.resize(544, 544),
        )
    }

    @Test
    fun `width-only resize preserves aspect ratio`() {
        val url = "https://lh3.googleusercontent.com/abc=w1000-h500-l90-rj"
        assertEquals(
            "https://lh3.googleusercontent.com/abc=w500-h250-l90-rj",
            url.resize(500, null),
        )
    }

    @Test
    fun `height-only resize preserves aspect ratio`() {
        val url = "https://lh3.googleusercontent.com/abc=w1000-h500-l90-rj"
        assertEquals(
            "https://lh3.googleusercontent.com/abc=w500-h250-l90-rj",
            url.resize(null, 250),
        )
    }

    @Test
    fun `small requested dimensions do not produce zero`() {
        val url = "https://lh3.googleusercontent.com/abc=w1080-h1080-l90-rj"
        assertEquals(
            "https://lh3.googleusercontent.com/abc=w1-h1-l90-rj",
            url.resize(1, null),
        )
    }

    @Test
    fun `lookalike hostnames are rejected`() {
        val fakeUrl = "https://fakegoogleusercontent.com/abc=w120-h120"
        assertEquals(fakeUrl, fakeUrl.resize(544, 544))

        val evilPrefixUrl = "https://evil-googleusercontent.com/abc=w120-h120"
        assertEquals(evilPrefixUrl, evilPrefixUrl.resize(544, 544))

        val evilSuffixUrl = "https://googleusercontent.com.evil.com/abc=w120-h120"
        assertEquals(evilSuffixUrl, evilSuffixUrl.resize(544, 544))
    }

    @Test
    fun `third party url containing i_ytimg in query parameter remains unchanged`() {
        val spoofedUrl = "https://evil.com/image.jpg?ref=i.ytimg.com&file=/hqdefault.jpg"
        assertEquals(spoofedUrl, spoofedUrl.resize(544, 544))
    }

    @Test
    fun `query parameters and fragments are preserved`() {
        val url = "https://lh3.googleusercontent.com/abc=w120-h120-l90-rj?token=123#section"
        assertEquals(
            "https://lh3.googleusercontent.com/abc=w544-h544-l90-rj?token=123#section",
            url.resize(544, 544),
        )
    }

    @Test
    fun `extremely large dimensions are clamped safely`() {
        val url = "https://lh3.googleusercontent.com/abc=w120-h120-l90-rj"
        assertEquals(
            "https://lh3.googleusercontent.com/abc=w16384-h16384-l90-rj",
            url.resize(99999, 99999),
        )
    }
}
