package com.metrolist.music.utils

import com.metrolist.innertube.models.Artist
import com.metrolist.innertube.models.SongItem
import com.metrolist.music.api.OpenRouterService
import com.metrolist.music.db.entities.Song
import com.metrolist.music.db.entities.SongEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FakeTestAiPlaylistDatabaseSource(
    private val extraSongs: List<Song> = emptyList()
) : AiDjDatabaseSource {
    val bhojpuriSong = Song(song = SongEntity(id = "bhojpuri_1", title = "Bhojpuri Party Blast"), artists = emptyList())
    val hindiRomantic = Song(song = SongEntity(id = "hindi_1", title = "Hindi Romantic Love Track"), artists = emptyList())
    val punjabiWorkout = Song(song = SongEntity(id = "punjabi_1", title = "Punjabi Workout Gym Track"), artists = emptyList())
    val relaxingSong = Song(song = SongEntity(id = "relax_1", title = "Evening Relaxing Acoustic"), artists = emptyList())

    override fun songsByNameAsc(): Flow<List<Song>> =
        flowOf(listOf(bhojpuriSong, hindiRomantic, punjabiWorkout, relaxingSong) + extraSongs)
    override fun likedSongsByNameAsc(): Flow<List<Song>> = flowOf(listOf(bhojpuriSong))
    override fun mostPlayedSongsStats(
        fromTimeStamp: java.time.LocalDateTime,
        limit: Int,
        offset: Int,
        toTimeStamp: java.time.LocalDateTime?
    ) = flowOf(emptyList<com.metrolist.music.db.entities.SongWithStats>())
}

class AiPlaylistGeneratorTest {

    @After
    fun tearDown() {
        OpenRouterService.customClient = null
    }

    private fun setMockOpenRouterInterceptor(handler: (Interceptor.Chain) -> Response) {
        OpenRouterService.customClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain -> handler(chain) })
            .build()
    }

    private fun createOpenRouterJsonResponse(
        chain: Interceptor.Chain,
        statusCode: Int,
        body: String
    ): Response {
        return Response.Builder()
            .request(chain.request())
            .protocol(Protocol.HTTP_1_1)
            .code(statusCode)
            .message(if (statusCode == 200) "OK" else "Error")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()
    }

    private fun openRouterPlaylistResponse(tracksJsonArray: String): String {
        val escaped = tracksJsonArray
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
        return """{"choices":[{"finish_reason":"stop","message":{"content":"$escaped"}}]}"""
    }

    @Test
    fun `parsePrompt extracts Bhojpuri language and Party mood correctly`() {
        val result = AiPlaylistGenerator.parsePrompt("Create a Bhojpuri party playlist")

        assertEquals("Bhojpuri", result.language)
        assertEquals("Party", result.mood)
        assertEquals("Bhojpuri Party Playlist", result.suggestedName)
    }

    @Test
    fun `parsePrompt extracts requested track count when specified in prompt`() {
        val result = AiPlaylistGenerator.parsePrompt("Create a 30-song evening relaxing playlist")

        assertEquals(30, result.requestedCount)
        assertEquals("Relaxing", result.mood)
    }

    @Test
    fun `parseAiJsonResponse parses valid json track array accurately`() {
        val jsonText = """
            [
                {"title": "Manoj Tiwari Special", "artist": "Manoj Tiwari"},
                {"title": "Lolipop Lagelu", "artist": "Pawan Singh"}
            ]
        """.trimIndent()

        val parsed = AiPlaylistGenerator.parseAiJsonResponse(jsonText)

        assertEquals(2, parsed.size)
        assertEquals("Manoj Tiwari Special", parsed[0].title)
        assertEquals("Manoj Tiwari", parsed[0].artist)
        assertEquals("Lolipop Lagelu", parsed[1].title)
        assertEquals("Pawan Singh", parsed[1].artist)
    }

    @Test
    fun `parseAiJsonResponse safely handles malformed json without crashing`() {
        val malformedJson = "This is not valid json content"
        val parsed = AiPlaylistGenerator.parseAiJsonResponse(malformedJson)

        assertTrue("Malformed JSON must return empty list safely", parsed.isEmpty())
    }

    @Test
    fun `normalizeText removes promotional tags but preserves meaningful parenthetical suffixes`() {
        assertEquals("kesariya", AiPlaylistGenerator.normalizeText("Kesariya (Official Video)"))
        assertEquals("kesariya", AiPlaylistGenerator.normalizeText("Kesariya [HD]"))
        assertEquals("kesariya acoustic version", AiPlaylistGenerator.normalizeText("Kesariya (Acoustic Version)"))
        assertEquals("kesariya unplugged", AiPlaylistGenerator.normalizeText("Kesariya (Unplugged)"))
        assertEquals("kesariya slowed reverb", AiPlaylistGenerator.normalizeText("Kesariya (Slowed Reverb)"))
        assertEquals("kesariya sad version", AiPlaylistGenerator.normalizeText("Kesariya (Sad Version)"))
        assertEquals("kesariya from brahmastra", AiPlaylistGenerator.normalizeText("Kesariya (From Brahmastra)"))
        assertEquals("far from home", AiPlaylistGenerator.normalizeText("Far From Home"))
    }

    @Test
    fun `matchesKeywordToken prevents substring false positives`() {
        assertFalse(
            "sad must not match Saturday",
            AiPlaylistGenerator.matchesKeywordToken("Saturday Night", "sad")
        )

        assertFalse(
            "rock must not match Rockstar",
            AiPlaylistGenerator.matchesKeywordToken("Rockstar Party", "rock")
        )

        assertFalse(
            "love must not match Glove",
            AiPlaylistGenerator.matchesKeywordToken("Glove", "love")
        )

        assertTrue(
            "Exact keyword match sad passes",
            AiPlaylistGenerator.matchesKeywordToken("Sad Acoustic Track", "sad")
        )

        assertTrue(
            "Case-insensitive keyword match passes",
            AiPlaylistGenerator.matchesKeywordToken("Sad Acoustic Track", "SAD")
        )

        assertTrue(
            "Multi-word phrase Lo-Fi Study passes",
            AiPlaylistGenerator.matchesKeywordToken("Study Lo-Fi Lounge", "Lo-Fi Study")
        )

        assertTrue(
            "Hindi Devanagari keyword राधा passes",
            AiPlaylistGenerator.matchesKeywordToken("राधा - Krishna", "राधा")
        )
    }

    @Test
    fun `matchesKeywordToken tests multiword keyword variants and intermediate words`() {
        assertTrue(
            "Lo-Fi Study vs Study Lo-Fi Lounge passes",
            AiPlaylistGenerator.matchesKeywordToken("Study Lo-Fi Lounge", "Lo-Fi Study")
        )

        assertTrue(
            "romantic love vs Love Romantic Night passes",
            AiPlaylistGenerator.matchesKeywordToken("Love Romantic Night", "romantic love")
        )

        assertTrue(
            "Bhojpuri Party vs Party Bhojpuri Mix passes",
            AiPlaylistGenerator.matchesKeywordToken("Party Bhojpuri Mix", "Bhojpuri Party")
        )

        assertTrue(
            "sad song vs sad song acoustic passes",
            AiPlaylistGenerator.matchesKeywordToken("sad song acoustic", "sad song")
        )

        assertTrue(
            "sad song vs sad unrelated song acoustic passes with intermediate words",
            AiPlaylistGenerator.matchesKeywordToken("sad unrelated song acoustic", "sad song")
        )
    }

    @Test
    fun `matchesKeywordToken tests Devanagari multiword matching`() {
        assertTrue(
            "Devanagari multiword keyword passes",
            AiPlaylistGenerator.matchesKeywordToken("राधा कृष्ण भजन", "राधा कृष्ण")
        )
    }

    @Test
    fun `isSearchResultRelevant accepts exact title and correct artist list`() {
        assertTrue(
            "Exact Kesariya title must evaluate relevant",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Kesariya",
                suggArtist = "Arijit Singh",
                itemTitle = "Kesariya",
                itemArtistList = listOf("Arijit Singh")
            )
        )

        assertTrue(
            "Exact Raataan Lambiyan title must evaluate relevant",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Raataan Lambiyan",
                suggArtist = "Jubin Nautiyal",
                itemTitle = "Raataan Lambiyan",
                itemArtistList = listOf("Jubin Nautiyal")
            )
        )

        assertTrue(
            "Exact Tum Hi Ho title must evaluate relevant",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Tum Hi Ho",
                suggArtist = "Arijit Singh",
                itemTitle = "Tum Hi Ho",
                itemArtistList = listOf("Arijit Singh")
            )
        )
    }

    @Test
    fun `isSearchResultRelevant accepts exact title with promotional Official Video and Audio metadata`() {
        assertTrue(
            "Title with Official Video tag accepts",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Kesariya",
                suggArtist = "Arijit Singh",
                itemTitle = "Kesariya (Official Video)",
                itemArtistList = listOf("Arijit Singh")
            )
        )

        assertTrue(
            "Title with Official Audio tag accepts",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Kesariya",
                suggArtist = "Arijit Singh",
                itemTitle = "Kesariya (Official Audio)",
                itemArtistList = listOf("Arijit Singh")
            )
        )
    }

    @Test
    fun `isSearchResultRelevant accepts exact single-token title`() {
        assertTrue(
            "Exact single-token title match accepted",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Maan",
                suggArtist = "Pawan Singh",
                itemTitle = "Maan",
                itemArtistList = listOf("Pawan Singh")
            )
        )
    }

    @Test
    fun `isSearchResultRelevant rejects single-token title vs Maan Something`() {
        assertFalse(
            "Single-token title vs longer title must be rejected",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Maan",
                suggArtist = "Pawan Singh",
                itemTitle = "Maan Something",
                itemArtistList = listOf("Pawan Singh")
            )
        )
    }

    @Test
    fun `isSearchResultRelevant rejects single-token title vs Something Maan`() {
        assertFalse(
            "Single-token title vs preceding title must be rejected",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Maan",
                suggArtist = "Pawan Singh",
                itemTitle = "Something Maan",
                itemArtistList = listOf("Pawan Singh")
            )
        )
    }

    @Test
    fun `isSearchResultRelevant accepts single and multiword titles with movie attribution rule`() {
        assertTrue(
            "Generic structural attribution rule must accept Kesariya (From Brahmastra)",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Kesariya",
                suggArtist = "Arijit Singh",
                itemTitle = "Kesariya (From Brahmastra)",
                itemArtistList = listOf("Arijit Singh")
            )
        )

        assertTrue(
            "Generic structural attribution rule must accept Raataan Lambiyan From Shershaah",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Raataan Lambiyan",
                suggArtist = "Jubin Nautiyal",
                itemTitle = "Raataan Lambiyan From Shershaah",
                itemArtistList = listOf("Jubin Nautiyal")
            )
        )

        assertTrue(
            "Generic structural attribution rule with Official Video metadata accepts",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Raataan Lambiyan",
                suggArtist = "Jubin Nautiyal",
                itemTitle = "Raataan Lambiyan From Shershaah (Official Video)",
                itemArtistList = listOf("Jubin Nautiyal")
            )
        )
    }

    @Test
    fun `isSearchResultRelevant rejects movie attribution with unrequested version modifiers`() {
        assertFalse(
            "Raataan Lambiyan vs Raataan Lambiyan Remix with same artist Jubin Nautiyal must be rejected",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Raataan Lambiyan",
                suggArtist = "Jubin Nautiyal",
                itemTitle = "Raataan Lambiyan Remix",
                itemArtistList = listOf("Jubin Nautiyal")
            )
        )

        assertFalse(
            "Raataan Lambiyan From Shershaah Remix must be rejected",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Raataan Lambiyan",
                suggArtist = "Jubin Nautiyal",
                itemTitle = "Raataan Lambiyan From Shershaah Remix",
                itemArtistList = listOf("Jubin Nautiyal")
            )
        )

        assertFalse(
            "Raataan Lambiyan From Shershaah Acoustic must be rejected",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Raataan Lambiyan",
                suggArtist = "Jubin Nautiyal",
                itemTitle = "Raataan Lambiyan From Shershaah Acoustic",
                itemArtistList = listOf("Jubin Nautiyal")
            )
        )

        assertFalse(
            "Raataan Lambiyan From trailing with no movie title must be rejected",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Raataan Lambiyan",
                suggArtist = "Jubin Nautiyal",
                itemTitle = "Raataan Lambiyan From",
                itemArtistList = listOf("Jubin Nautiyal")
            )
        )
    }

    @Test
    fun `isSearchResultRelevant rejects Kesariya Acoustic and Kesariya Sad Version`() {
        assertFalse(
            "Kesariya vs Kesariya Acoustic must be rejected",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Kesariya",
                suggArtist = "Arijit Singh",
                itemTitle = "Kesariya Acoustic",
                itemArtistList = listOf("Arijit Singh")
            )
        )

        assertFalse(
            "Kesariya vs Kesariya Sad Version must be rejected",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Kesariya",
                suggArtist = "Arijit Singh",
                itemTitle = "Kesariya Sad Version",
                itemArtistList = listOf("Arijit Singh")
            )
        )
    }

    @Test
    fun `isSearchResultRelevant rejects Maan Theme and Maan Soundtrack without hardcoded exceptions`() {
        assertFalse(
            "Maan vs Maan Theme must be rejected without hardcoded keyword exceptions",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Maan",
                suggArtist = "Pawan Singh",
                itemTitle = "Maan Theme",
                itemArtistList = listOf("Pawan Singh")
            )
        )

        assertFalse(
            "Maan vs Maan Soundtrack must be rejected without hardcoded keyword exceptions",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Maan",
                suggArtist = "Pawan Singh",
                itemTitle = "Maan Soundtrack",
                itemArtistList = listOf("Pawan Singh")
            )
        )
    }

    @Test
    fun `isSearchResultRelevant rejects multi-token title with partial token overlap`() {
        assertFalse(
            "Raataan Lambiyan vs Raataan Lambiyans must be rejected",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Raataan Lambiyan",
                suggArtist = "Jubin Nautiyal",
                itemTitle = "Raataan Lambiyans",
                itemArtistList = listOf("Jubin Nautiyal")
            )
        )

        assertFalse(
            "Kesariya Acoustic vs Kesariya Acoustics must be rejected",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Kesariya Acoustic",
                suggArtist = "Arijit Singh",
                itemTitle = "Kesariya Acoustics",
                itemArtistList = listOf("Arijit Singh")
            )
        )

        assertFalse(
            "Tum Hi Ho vs Tum Hi Hoo must be rejected",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Tum Hi Ho",
                suggArtist = "Arijit Singh",
                itemTitle = "Tum Hi Hoo",
                itemArtistList = listOf("Arijit Singh")
            )
        )
    }

    @Test
    fun `isSearchResultRelevant rejects multi-token title when one token is missing`() {
        assertFalse(
            "Multi-token title with missing token must be rejected",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Raataan Lambiyan",
                suggArtist = "Jubin Nautiyal",
                itemTitle = "Raataan Remix",
                itemArtistList = listOf("Jubin Nautiyal")
            )
        )
    }

    @Test
    fun `isSearchResultRelevant rejects common word overlap with same artist`() {
        assertFalse(
            "Party Song vs Random Party Track with same artist must be rejected",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Party Song",
                suggArtist = "Badshah",
                itemTitle = "Random Party Track",
                itemArtistList = listOf("Badshah")
            )
        )

        assertFalse(
            "Love Music vs Random Love Track with same artist must be rejected",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Love Music",
                suggArtist = "Arijit Singh",
                itemTitle = "Random Love Track",
                itemArtistList = listOf("Arijit Singh")
            )
        )
    }

    @Test
    fun `isSearchResultRelevant handles Devanagari titles and matras accurately`() {
        assertTrue(
            "Exact Devanagari title matches",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "केसरिया",
                suggArtist = "अरिजीत सिंह",
                itemTitle = "केसरिया",
                itemArtistList = listOf("अरिजीत सिंह")
            )
        )

        assertFalse(
            "Different Devanagari title rejected",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "केसरिया",
                suggArtist = "अरिजीत सिंह",
                itemTitle = "राधा",
                itemArtistList = listOf("अरिजीत सिंह")
            )
        )
    }

    @Test
    fun `isSearchResultRelevant handles punctuation and whitespace variations`() {
        assertTrue(
            "Punctuation and whitespace variations must evaluate relevant",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Lolipop-Lagelu!",
                suggArtist = "Pawan   Singh",
                itemTitle = "Lolipop Lagelu",
                itemArtistList = listOf("Pawan Singh")
            )
        )
    }

    @Test
    fun `isSearchResultRelevant rejects correct title but wrong artist`() {
        assertFalse(
            "Matching title but wrong artist must be rejected",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Lolipop Lagelu",
                suggArtist = "Pawan Singh",
                itemTitle = "Lolipop Lagelu Cover",
                itemArtistList = listOf("Unknown Cover Band")
            )
        )
    }

    @Test
    fun `isSearchResultRelevant rejects Pawan Singh vs Pawan Kumar and Arijit Singh vs Arijit Sharma`() {
        assertFalse(
            "Pawan Singh vs Pawan Kumar must be rejected",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Lolipop Lagelu",
                suggArtist = "Pawan Singh",
                itemTitle = "Lolipop Lagelu",
                itemArtistList = listOf("Pawan Kumar")
            )
        )

        assertFalse(
            "Arijit Singh vs Arijit Sharma must be rejected",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Tum Hi Ho",
                suggArtist = "Arijit Singh",
                itemTitle = "Tum Hi Ho",
                itemArtistList = listOf("Arijit Sharma")
            )
        )
    }

    @Test
    fun `isSearchResultRelevant rejects AR Rahman vs Rahman and AR Rahman vs R Rahman`() {
        assertFalse(
            "A.R. Rahman vs Rahman must be rejected due to missing initials",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Kun Faya Kun",
                suggArtist = "A.R. Rahman",
                itemTitle = "Kun Faya Kun",
                itemArtistList = listOf("Rahman")
            )
        )

        assertFalse(
            "A.R. Rahman vs R. Rahman must be rejected due to initial mismatch",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Kun Faya Kun",
                suggArtist = "A.R. Rahman",
                itemTitle = "Kun Faya Kun",
                itemArtistList = listOf("R. Rahman")
            )
        )

        assertFalse(
            "R. Rahman vs Rahman must be rejected due to missing initial",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Kun Faya Kun",
                suggArtist = "R. Rahman",
                itemTitle = "Kun Faya Kun",
                itemArtistList = listOf("Rahman")
            )
        )

        assertTrue(
            "A R Rahman vs A.R. Rahman must pass as equivalent punctuation variation",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Kun Faya Kun",
                suggArtist = "A R Rahman",
                itemTitle = "Kun Faya Kun",
                itemArtistList = listOf("A.R. Rahman")
            )
        )
    }

    @Test
    fun `isSearchResultRelevant rejects Arijit Singh vs Arijit and verifies single and Neha Kakkar artist`() {
        assertFalse(
            "Arijit Singh vs Arijit must be rejected due to missing surname",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Tum Hi Ho",
                suggArtist = "Arijit Singh",
                itemTitle = "Tum Hi Ho",
                itemArtistList = listOf("Arijit")
            )
        )

        assertTrue(
            "Pritam vs Pritam single-name artist passes",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Kesariya",
                suggArtist = "Pritam",
                itemTitle = "Kesariya",
                itemArtistList = listOf("Pritam")
            )
        )

        assertTrue(
            "Neha Kakkar vs Neha Kakkar passes",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Mile Ho Tum",
                suggArtist = "Neha Kakkar",
                itemTitle = "Mile Ho Tum",
                itemArtistList = listOf("Neha Kakkar")
            )
        )
    }

    @Test
    fun `isSearchResultRelevant accepts reversed collaborator order and feat separators`() {
        assertTrue(
            "Reversed collaborator order must evaluate relevant",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Tum Hi Ho",
                suggArtist = "Arijit Singh & Shreya Ghoshal",
                itemTitle = "Tum Hi Ho",
                itemArtistList = listOf("Shreya Ghoshal", "Arijit Singh")
            )
        )

        assertTrue(
            "feat and with collaborator separators pass",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Tum Hi Ho",
                suggArtist = "Arijit Singh feat. Shreya Ghoshal",
                itemTitle = "Tum Hi Ho",
                itemArtistList = listOf("Shreya Ghoshal", "Arijit Singh")
            )
        )
    }

    @Test
    fun `isSearchResultRelevant handles Hindi and Devanagari artist names accurately`() {
        assertTrue(
            "Exact Hindi artist name matches",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Mile Ho Tum",
                suggArtist = "नेहा कक्कर",
                itemTitle = "Mile Ho Tum",
                itemArtistList = listOf("नेहा कक्कर")
            )
        )

        assertFalse(
            "Different Hindi artist name rejected",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Mile Ho Tum",
                suggArtist = "नेहा कक्कर",
                itemTitle = "Mile Ho Tum",
                itemArtistList = listOf("नेहा शर्मा")
            )
        )
    }

    @Test
    fun `isSearchResultRelevant rejects malformed, whitespace and punctuation only artist inputs`() {
        assertFalse(
            "Whitespace-only artist name rejected",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Mile Ho Tum",
                suggArtist = "   ",
                itemTitle = "Mile Ho Tum",
                itemArtistList = listOf("Neha Kakkar")
            )
        )

        assertFalse(
            "Punctuation-only artist name rejected",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Mile Ho Tum",
                suggArtist = "... --- !!!",
                itemTitle = "Mile Ho Tum",
                itemArtistList = listOf("Neha Kakkar")
            )
        )
    }

    @Test
    fun `isSearchResultRelevant rejects duplicate suggested collaborators`() {
        assertFalse(
            "Duplicate suggested collaborators must be rejected",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Tum Hi Ho",
                suggArtist = "Arijit Singh & Arijit Singh",
                itemTitle = "Tum Hi Ho",
                itemArtistList = listOf("Arijit Singh", "Shreya Ghoshal")
            )
        )
    }

    @Test
    fun `isSearchResultRelevant rejects duplicate actual artist entries`() {
        assertFalse(
            "Duplicate actual artist entries must be rejected",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Lolipop Lagelu",
                suggArtist = "Pawan Singh",
                itemTitle = "Lolipop Lagelu",
                itemArtistList = listOf("Pawan Singh", "Pawan Singh")
            )
        )
    }

    @Test
    fun `isSearchResultRelevant rejects blank actual artist entry`() {
        assertFalse(
            "Blank actual artist entry in list must be rejected",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Lolipop Lagelu",
                suggArtist = "Pawan Singh",
                itemTitle = "Lolipop Lagelu",
                itemArtistList = listOf("Pawan Singh", "")
            )
        )
    }

    @Test
    fun `isSearchResultRelevant rejects single actual artist satisfying two suggested collaborators`() {
        assertFalse(
            "Single actual artist trying to satisfy two suggested collaborators must fail",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Tum Hi Ho",
                suggArtist = "Arijit Singh & Shreya Ghoshal",
                itemTitle = "Tum Hi Ho",
                itemArtistList = listOf("Arijit Singh")
            )
        )
    }

    @Test
    fun `isSearchResultRelevant rejects blank suggested artist`() {
        assertFalse(
            "Blank suggested artist must be rejected to ensure artist verification",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Lolipop Lagelu",
                suggArtist = "",
                itemTitle = "Lolipop Lagelu",
                itemArtistList = listOf("Pawan Singh")
            )
        )
    }

    @Test
    fun `isSearchResultRelevant rejects collaboration with missing or different main artist`() {
        assertFalse(
            "Collaboration with missing main artist must be rejected",
            AiPlaylistGenerator.isSearchResultRelevant(
                suggTitle = "Tum Hi Ho",
                suggArtist = "Arijit Singh & Shreya Ghoshal",
                itemTitle = "Tum Hi Ho",
                itemArtistList = listOf("Shreya Ghoshal", "Sunidhi Chauhan")
            )
        )
    }

    @Test
    fun `normalizeText preserves Devanagari vowel signs and combining marks`() {
        val normalizedHindi = AiPlaylistGenerator.normalizeText("राधा - Krishna (Official Audio)")
        assertEquals("राधा krishna", normalizedHindi)
    }

    @Test
    fun `english playlist prompt generates verified tracks via AI and local fallback`() = runBlocking {
        val englishLocal = Song(
            song = SongEntity(id = "english_1", title = "English Romantic Ballad"),
            artists = emptyList()
        )
        val fakeSource = FakeTestAiPlaylistDatabaseSource(extraSongs = listOf(englishLocal))

        // 1. Ordinary English prompt without explicit "English" keyword (local)
        val (ordinaryName, ordinarySongs) = AiPlaylistGenerator.generatePlaylistFromPrompt(
            prompt = "Evening relaxing playlist",
            dataSource = fakeSource,
            targetCount = 10
        )
        assertEquals("Relaxing Playlist", ordinaryName)
        assertEquals(listOf("relax_1"), ordinarySongs.map { it.id })

        // 2. Explicit English prompt with local DB matching (no cross-language pollution)
        val (explicitLocalName, explicitLocalSongs) = AiPlaylistGenerator.generatePlaylistFromPrompt(
            prompt = "English romantic songs",
            dataSource = fakeSource,
            targetCount = 10
        )
        assertEquals("English Romantic Playlist", explicitLocalName)
        assertEquals(listOf("english_1"), explicitLocalSongs.map { it.id })

        // 3. Explicit English prompt with AI + YouTube search verification
        setMockOpenRouterInterceptor { chain ->
            createOpenRouterJsonResponse(
                chain,
                200,
                openRouterPlaylistResponse("""[{"title":"Perfect","artist":"Ed Sheeran"}]""")
            )
        }
        val (aiName, aiSongs) = AiPlaylistGenerator.generatePlaylistFromPrompt(
            prompt = "English romantic songs",
            dataSource = fakeSource,
            openRouterApiKey = "fake_api_key",
            targetCount = 10,
            searchSongs = { query ->
                if (query.contains("Perfect")) {
                    listOf(
                        SongItem(
                            id = "yt_en_1",
                            title = "Perfect",
                            artists = listOf(Artist(id = "a_ed", name = "Ed Sheeran")),
                            thumbnail = "https://example.com/thumb.jpg"
                        )
                    )
                } else emptyList()
            }
        )
        assertEquals("English Romantic Playlist", aiName)
        assertTrue(aiSongs.any { it.id == "yt_en_1" && it.title == "Perfect" })
    }

    @Test
    fun `hindi playlist prompt generates matching local and AI verified tracks`() = runBlocking {
        val fakeSource = FakeTestAiPlaylistDatabaseSource()

        val (localName, localSongs) = AiPlaylistGenerator.generatePlaylistFromPrompt(
            prompt = "Hindi Romantic Melodies",
            dataSource = fakeSource,
            targetCount = 10
        )
        assertEquals("Hindi Romantic Playlist", localName)
        assertEquals(listOf("hindi_1"), localSongs.map { it.id })

        setMockOpenRouterInterceptor { chain ->
            createOpenRouterJsonResponse(
                chain,
                200,
                openRouterPlaylistResponse("""[{"title":"Kesariya","artist":"Arijit Singh"}]""")
            )
        }
        val (aiName, aiSongs) = AiPlaylistGenerator.generatePlaylistFromPrompt(
            prompt = "Hindi Romantic Melodies",
            dataSource = fakeSource,
            openRouterApiKey = "fake_api_key",
            targetCount = 10,
            searchSongs = {
                listOf(
                    SongItem(
                        id = "yt_hi_1",
                        title = "Kesariya (From Brahmastra)",
                        artists = listOf(Artist(id = "a_arijit", name = "Arijit Singh")),
                        thumbnail = "https://example.com/hi.jpg"
                    )
                )
            }
        )
        assertEquals("Hindi Romantic Playlist", aiName)
        assertTrue(aiSongs.any { it.id == "yt_hi_1" })
    }

    @Test
    fun `bhojpuri playlist prompt generates matching local and AI verified tracks`() = runBlocking {
        val fakeSource = FakeTestAiPlaylistDatabaseSource()

        val (localName, localSongs) = AiPlaylistGenerator.generatePlaylistFromPrompt(
            prompt = "Bhojpuri party mix",
            dataSource = fakeSource,
            targetCount = 10
        )
        assertEquals("Bhojpuri Party Playlist", localName)
        assertEquals(listOf("bhojpuri_1"), localSongs.map { it.id })

        setMockOpenRouterInterceptor { chain ->
            createOpenRouterJsonResponse(
                chain,
                200,
                openRouterPlaylistResponse("""[{"title":"Lolipop Lagelu","artist":"Pawan Singh"}]""")
            )
        }
        val (aiName, aiSongs) = AiPlaylistGenerator.generatePlaylistFromPrompt(
            prompt = "Bhojpuri Party Hits",
            dataSource = fakeSource,
            openRouterApiKey = "fake_api_key",
            targetCount = 10,
            searchSongs = {
                listOf(
                    SongItem(
                        id = "yt_bh_1",
                        title = "Lolipop Lagelu",
                        artists = listOf(Artist(id = "a_pawan", name = "Pawan Singh")),
                        thumbnail = "https://example.com/bh.jpg"
                    )
                )
            }
        )
        assertEquals("Bhojpuri Party Playlist", aiName)
        assertTrue(aiSongs.any { it.id == "yt_bh_1" })
    }

    @Test
    fun `punjabi playlist prompt generates matching local and AI verified tracks`() = runBlocking {
        val fakeSource = FakeTestAiPlaylistDatabaseSource()

        val (localName, localSongs) = AiPlaylistGenerator.generatePlaylistFromPrompt(
            prompt = "Punjabi Energetic Beats",
            dataSource = fakeSource,
            targetCount = 10
        )
        assertEquals("Punjabi Workout Playlist", localName)
        assertEquals(listOf("punjabi_1"), localSongs.map { it.id })

        setMockOpenRouterInterceptor { chain ->
            createOpenRouterJsonResponse(
                chain,
                200,
                openRouterPlaylistResponse("""[{"title":"295","artist":"Sidhu Moose Wala"}]""")
            )
        }
        val (aiName, aiSongs) = AiPlaylistGenerator.generatePlaylistFromPrompt(
            prompt = "Punjabi Energetic Beats",
            dataSource = fakeSource,
            openRouterApiKey = "fake_api_key",
            targetCount = 10,
            searchSongs = {
                listOf(
                    SongItem(
                        id = "yt_pa_1",
                        title = "295 (Official Audio)",
                        artists = listOf(Artist(id = "a_smw", name = "Sidhu Moose Wala")),
                        thumbnail = "https://example.com/pa.jpg"
                    )
                )
            }
        )
        assertEquals("Punjabi Workout Playlist", aiName)
        assertTrue(aiSongs.any { it.id == "yt_pa_1" })
    }

    @Test
    fun `haryanvi playlist prompt generates matching local and AI verified tracks`() = runBlocking {
        val haryanviWorkout = Song(
            song = SongEntity(id = "haryanvi_1", title = "Haryanvi Workout Gym Mix"),
            artists = emptyList()
        )
        val fakeSource = FakeTestAiPlaylistDatabaseSource(extraSongs = listOf(haryanviWorkout))

        val (localName, localSongs) = AiPlaylistGenerator.generatePlaylistFromPrompt(
            prompt = "Haryanvi Workout Gym Mix",
            dataSource = fakeSource,
            targetCount = 10
        )
        assertEquals("Haryanvi Workout Playlist", localName)
        assertEquals(listOf("haryanvi_1"), localSongs.map { it.id })

        setMockOpenRouterInterceptor { chain ->
            createOpenRouterJsonResponse(
                chain,
                200,
                openRouterPlaylistResponse("""[{"title":"52 Gaj Ka Daman","artist":"Renuka Panwar"}]""")
            )
        }
        val (aiName, aiSongs) = AiPlaylistGenerator.generatePlaylistFromPrompt(
            prompt = "Haryanvi Workout Gym Mix",
            dataSource = fakeSource,
            openRouterApiKey = "fake_api_key",
            targetCount = 10,
            searchSongs = {
                listOf(
                    SongItem(
                        id = "yt_hr_1",
                        title = "52 Gaj Ka Daman",
                        artists = listOf(Artist(id = "a_renuka", name = "Renuka Panwar")),
                        thumbnail = "https://example.com/hr.jpg"
                    )
                )
            }
        )
        assertEquals("Haryanvi Workout Playlist", aiName)
        assertTrue(aiSongs.any { it.id == "yt_hr_1" })
    }

    @Test
    fun `empty or invalid prompt returns empty playlist without calling AI`() = runBlocking {
        val fakeSource = FakeTestAiPlaylistDatabaseSource()
        var aiNetworkCalls = 0
        setMockOpenRouterInterceptor { chain ->
            aiNetworkCalls++
            createOpenRouterJsonResponse(chain, 500, "Should not be called")
        }

        val (emptyName, emptySongs) = AiPlaylistGenerator.generatePlaylistFromPrompt(
            prompt = "",
            dataSource = fakeSource,
            openRouterApiKey = "fake_api_key"
        )
        assertEquals("AI Mix", emptyName)
        assertTrue(emptySongs.isEmpty())

        val (blankName, blankSongs) = AiPlaylistGenerator.generatePlaylistFromPrompt(
            prompt = "   \t\n  ",
            dataSource = fakeSource,
            openRouterApiKey = "fake_api_key"
        )
        assertEquals("AI Mix", blankName)
        assertTrue(blankSongs.isEmpty())

        val (punctName, punctSongs) = AiPlaylistGenerator.generatePlaylistFromPrompt(
            prompt = "!!! --- ???",
            dataSource = fakeSource,
            openRouterApiKey = "fake_api_key"
        )
        assertEquals("AI Mix", punctName)
        assertTrue(punctSongs.isEmpty())
        assertEquals("Empty or punctuation-only prompts must not invoke AI API", 0, aiNetworkCalls)

        val (_, invalidSongs) = AiPlaylistGenerator.generatePlaylistFromPrompt(
            prompt = "xyzzyqwertyuiop",
            dataSource = fakeSource,
            openRouterApiKey = null
        )
        assertTrue(invalidSongs.isEmpty())
    }

    @Test
    fun `AI and API failures safely fall back to matching local tracks without crashing`() = runBlocking {
        val fakeSource = FakeTestAiPlaylistDatabaseSource()

        // 1. HTTP 401 client error from AI provider falls back cleanly to local matching tracks
        setMockOpenRouterInterceptor { chain ->
            createOpenRouterJsonResponse(chain, 401, """{"error":{"message":"Invalid API key"}}""")
        }
        val (fallbackName, fallbackSongs) = AiPlaylistGenerator.generatePlaylistFromPrompt(
            prompt = "Hindi Romantic Melodies",
            dataSource = fakeSource,
            openRouterApiKey = "invalid_key",
            targetCount = 10
        )
        assertEquals("Hindi Romantic Playlist", fallbackName)
        assertEquals(listOf("hindi_1"), fallbackSongs.map { it.id })

        // 2. HTTP 500 server error with no matching local tracks returns empty list safely
        setMockOpenRouterInterceptor { chain ->
            createOpenRouterJsonResponse(chain, 500, "Internal Server Error")
        }
        val (noLocalName, noLocalSongs) = AiPlaylistGenerator.generatePlaylistFromPrompt(
            prompt = "Tamil Classical Playlist",
            dataSource = fakeSource,
            openRouterApiKey = "fake_key",
            targetCount = 10
        )
        assertEquals("Tamil Classical Playlist", noLocalName)
        assertTrue(noLocalSongs.isEmpty())

        // 3. Per-track YouTube search exception does not abort remaining suggestions
        setMockOpenRouterInterceptor { chain ->
            createOpenRouterJsonResponse(
                chain,
                200,
                openRouterPlaylistResponse(
                    """[{"title":"Failing Track","artist":"Artist 1"},{"title":"Lolipop Lagelu","artist":"Pawan Singh"}]"""
                )
            )
        }
        val (_, partialAiSongs) = AiPlaylistGenerator.generatePlaylistFromPrompt(
            prompt = "Bhojpuri Party Hits",
            dataSource = fakeSource,
            openRouterApiKey = "fake_key",
            targetCount = 10,
            searchSongs = { query ->
                if (query.contains("Failing Track")) {
                    throw RuntimeException("Simulated network timeout")
                }
                listOf(
                    SongItem(
                        id = "yt_bh_2",
                        title = "Lolipop Lagelu",
                        artists = listOf(Artist(id = "a_pawan", name = "Pawan Singh")),
                        thumbnail = "https://example.com/bh2.jpg"
                    )
                )
            }
        )
        assertTrue(partialAiSongs.any { it.id == "yt_bh_2" })
    }

    @Test
    fun `unrelated local songs are never inserted merely to fill requested playlist count`() = runBlocking {
        val fakeSource = FakeTestAiPlaylistDatabaseSource()

        val (suggestedName, songs) = AiPlaylistGenerator.generatePlaylistFromPrompt(
            prompt = "Pop Workout",
            dataSource = fakeSource,
            targetCount = 20
        )

        // Only songs matching "Workout" or "Pop" keywords should be returned (1 song: Punjabi Workout Gym Track),
        // unrelated songs like "Bhojpuri Party Blast" or "Hindi Romantic" must NOT be inserted as filler!
        assertEquals("Workout Pop Playlist", suggestedName)
        assertEquals("Unrelated local songs must not be inserted as filler", 1, songs.size)
        assertEquals("punjabi_1", songs.first().id)
    }
}
