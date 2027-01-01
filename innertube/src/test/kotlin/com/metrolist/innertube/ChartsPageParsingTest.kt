package com.metrolist.innertube

import com.metrolist.innertube.models.ArtistItem
import com.metrolist.innertube.models.PlaylistItem
import com.metrolist.innertube.models.SongItem
import com.metrolist.innertube.models.response.BrowseResponse
import com.metrolist.innertube.pages.ChartsPage
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartsPageParsingTest {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        explicitNulls = false
    }

    @Test
    fun parseChartsResponse_extractsContinuationSectionsSongsPlaylistsAndArtists() {
        val raw = """
            {
              "responseContext": {},
              "continuationContents": {
                "sectionListContinuation": {
                  "contents": [
                    {
                      "musicCarouselShelfRenderer": {
                        "itemSize": "MUSIC_CAROUSEL_ITEM_SIZE_SMALL",
                        "header": {
                          "musicCarouselShelfBasicHeaderRenderer": {
                            "title": { "runs": [ { "text": "Top charts" } ] }
                          }
                        },
                        "contents": [
                          {
                            "musicTwoRowItemRenderer": {
                              "title": { "runs": [ { "text": "Chart Song" } ] },
                              "subtitle": { "runs": [ { "text": "Artist A" } ] },
                              "thumbnailRenderer": {
                                "musicThumbnailRenderer": {
                                  "thumbnail": { "thumbnails": [ { "url": "https://img/song.jpg", "width": 226, "height": 226 } ] }
                                }
                              },
                              "navigationEndpoint": {
                                "watchEndpoint": {
                                  "videoId": "vid1",
                                  "watchEndpointMusicSupportedConfigs": {
                                    "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_ATV" }
                                  }
                                }
                              }
                            }
                          },
                          {
                            "musicTwoRowItemRenderer": {
                              "title": { "runs": [ { "text": "Top 100 Global" } ] },
                              "subtitle": { "runs": [ { "text": "YouTube Music" } ] },
                              "thumbnailRenderer": {
                                "musicThumbnailRenderer": {
                                  "thumbnail": { "thumbnails": [ { "url": "https://img/pl.jpg", "width": 226, "height": 226 } ] }
                                }
                              },
                              "navigationEndpoint": {
                                "browseEndpoint": {
                                  "browseId": "VLPL123",
                                  "browseEndpointContextSupportedConfigs": {
                                    "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_PLAYLIST" }
                                  }
                                }
                              }
                            }
                          },
                          {
                            "musicTwoRowItemRenderer": {
                              "title": { "runs": [ { "text": "Artist X" } ] },
                              "subtitle": { "runs": [ { "text": "Artist" } ] },
                              "thumbnailRenderer": {
                                "musicThumbnailRenderer": {
                                  "thumbnail": { "thumbnails": [ { "url": "https://img/art.jpg", "width": 226, "height": 226 } ] }
                                }
                              },
                              "navigationEndpoint": {
                                "browseEndpoint": {
                                  "browseId": "UCartistX",
                                  "browseEndpointContextSupportedConfigs": {
                                    "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ARTIST" }
                                  }
                                }
                              }
                            }
                          }
                        ]
                      }
                    }
                  ],
                  "continuations": [
                    { "nextContinuationData": { "continuation": "next_page_token" } }
                  ]
                }
              }
            }
        """.trimIndent()

        val response = json.decodeFromString<BrowseResponse>(raw)
        val page = YouTube.parseChartsResponse(response)

        assertEquals("next_page_token", page.continuation)
        assertEquals(1, page.sections.size)
        val section = page.sections.first()
        assertEquals("Top charts", section.title)
        assertEquals(ChartsPage.ChartType.TOP, section.chartType)
        assertEquals(3, section.items.size)
        assertTrue(section.items[0] is SongItem)
        assertEquals("vid1", section.items[0].id)
        assertTrue(section.items[1] is PlaylistItem)
        assertEquals("PL123", section.items[1].id)
        assertTrue(section.items[2] is ArtistItem)
        assertEquals("UCartistX", section.items[2].id)
    }

    @Test
    fun parseChartsResponse_emptyContents_returnsEmptySections() {
        val raw = """
            {
              "responseContext": {}
            }
        """.trimIndent()
        val response = json.decodeFromString<BrowseResponse>(raw)
        val page = YouTube.parseChartsResponse(response)

        assertTrue(page.sections.isEmpty())
        assertNull(page.continuation)
    }
}
