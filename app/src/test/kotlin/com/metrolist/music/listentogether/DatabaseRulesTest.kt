package com.metrolist.music.listentogether

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DatabaseRulesTest {
    private fun resolveProjectFile(name: String): File {
        val candidates =
            listOf(
                File(name),
                File("../$name"),
                File("C:/Users/mishr/Downloads/Sargam/Sargam/$name"),
            )
        return candidates.firstOrNull { it.isFile }
            ?: error("Could not locate $name from working dir ${File(".").absolutePath}")
    }

    private fun loadRulesRoot(): JsonObject {
        val rulesFile = resolveProjectFile("database.rules.json")
        val parsed = Json.parseToJsonElement(rulesFile.readText()).jsonObject
        return parsed["rules"]?.jsonObject ?: error("Missing top-level 'rules' object")
    }

    private fun collectRuleExpressions(
        node: JsonElement,
        path: String = "rules",
        out: MutableList<Pair<String, JsonPrimitive>> = mutableListOf(),
    ): List<Pair<String, JsonPrimitive>> {
        when (node) {
            is JsonObject -> {
                for ((key, value) in node) {
                    val childPath = "$path/$key"
                    if ((key == ".read" || key == ".write") && value is JsonPrimitive) {
                        out += childPath to value
                    } else {
                        collectRuleExpressions(value, childPath, out)
                    }
                }
            }
            is JsonArray -> {
                node.forEachIndexed { idx, elem ->
                    collectRuleExpressions(elem, "$path[$idx]", out)
                }
            }
            is JsonPrimitive -> Unit
        }
        return out
    }

    @Test
    fun `database rules deny root and rooms list access and never allow public read or write`() {
        val rules = loadRulesRoot()
        assertEquals(false, rules[".read"]?.jsonPrimitive?.booleanOrNull)
        assertEquals(false, rules[".write"]?.jsonPrimitive?.booleanOrNull)

        val rooms = rules["rooms"]?.jsonObject
        assertNotNull(rooms)
        assertEquals(false, rooms!![".read"]?.jsonPrimitive?.booleanOrNull)
        assertEquals(false, rooms[".write"]?.jsonPrimitive?.booleanOrNull)

        val allRules = collectRuleExpressions(rules)
        assertTrue("Expected security rule expressions", allRules.isNotEmpty())
        allRules.forEach { (path, primitive) ->
            assertFalse("Public true rule is forbidden at $path", primitive.booleanOrNull == true)
            if (primitive.isString) {
                assertTrue("Rule at $path must require Firebase auth", primitive.content.contains("auth != null"))
            }
        }
    }

    @Test
    fun `room rules enforce host authority, membership scoping, server timestamps, and ttl bounds`() {
        val rules = loadRulesRoot()
        val room = rules["rooms"]!!.jsonObject["\$roomCode"]!!.jsonObject

        val meta = room["meta"]!!.jsonObject
        val metaRead = meta[".read"]!!.jsonPrimitive.content
        val metaWrite = meta[".write"]!!.jsonPrimitive.content
        assertTrue(metaRead.contains("^[A-Z0-9]{4,10}$"))
        assertTrue(metaRead.contains("joinRequests').child(auth.uid).exists()"))
        assertTrue(metaWrite.contains("createdAt').val() === now"))
        assertTrue(metaWrite.contains("lastActiveAt').val() === now"))
        assertTrue(metaWrite.contains("expiresAt').val() === data.child('expiresAt').val()"))
        assertTrue(metaWrite.contains("expiresAt').val() <= now + 86400000"))
        assertTrue(metaWrite.contains("data.child('hostId').val() === auth.uid"))

        val users = room["users"]!!.jsonObject
        assertTrue(users[".read"]!!.jsonPrimitive.content.contains("data.child(auth.uid).exists()"))
        assertTrue(users[".write"]!!.jsonPrimitive.content.contains("!newData.exists()"))
        assertTrue(users[".write"]!!.jsonPrimitive.content.contains("meta/hostId').val() === auth.uid"))
        val userRead = users["\$uid"]!!.jsonObject[".read"]!!.jsonPrimitive.content
        assertTrue(userRead.contains("\$uid === auth.uid"))
        assertTrue(userRead.contains("meta/hostId').val() === auth.uid"))
        val userWrite = users["\$uid"]!!.jsonObject[".write"]!!.jsonPrimitive.content
        assertTrue(userWrite.contains("meta/hostId').val() === auth.uid"))
        assertTrue(userWrite.contains("blocked').child(auth.uid).exists()"))
        assertTrue(userWrite.contains("joinedAt').val() === now"))
        assertTrue(userWrite.contains("lastSeen').val() === now"))

        val playback = room["playback"]!!.jsonObject
        val playbackRead = playback[".read"]!!.jsonPrimitive.content
        val playbackWrite = playback[".write"]!!.jsonPrimitive.content
        assertTrue(playbackRead.contains("users').child(auth.uid).exists()"))
        assertTrue(playbackWrite.contains("meta/hostId').val() === auth.uid"))
        assertTrue(playbackWrite.contains("meta/expiresAt').val() > now"))
        assertTrue(playbackWrite.contains("updatedBy').val() === auth.uid"))
        assertTrue(playbackWrite.contains("serverTime').val() === now"))
        assertTrue(playbackWrite.contains("revision').val() >= data.child('revision').val()"))

        val bufferSignalWrite = room["bufferSignal"]!!.jsonObject[".write"]!!.jsonPrimitive.content
        assertTrue(bufferSignalWrite.contains("meta/hostId').val() === auth.uid"))
        assertTrue(bufferSignalWrite.contains("completedAt').val() === now"))

        val suggestionWrite = room["suggestions"]!!.jsonObject["\$suggestionId"]!!.jsonObject[".write"]!!.jsonPrimitive.content
        assertTrue(suggestionWrite.contains("fromUsername').val() === root.child('rooms').child(\$roomCode).child('users').child(auth.uid).child('username').val()"))
        assertTrue(suggestionWrite.contains("meta/expiresAt').val() > now"))
        assertTrue(suggestionWrite.contains("!root.child('rooms').child(\$roomCode).child('meta/isClosed').val()"))

        val blockedWrite = room["blocked"]!!.jsonObject["\$uid"]!!.jsonObject[".write"]!!.jsonPrimitive.content
        assertTrue(blockedWrite.contains("meta/hostId').val() === auth.uid"))
        assertTrue(blockedWrite.contains("blockedAt').val() === now"))

        val kickedWrite = room["kicked"]!!.jsonObject["\$uid"]!!.jsonObject[".write"]!!.jsonPrimitive.content
        assertTrue(kickedWrite.contains("kickedAt').val() === now"))

        listOf("joinRequests", "buffering", "suggestions", "blocked", "kicked").forEach { nodeName ->
            val nodeWrite = room[nodeName]!!.jsonObject[".write"]!!.jsonPrimitive.content
            assertTrue("Host cleanup delete rule missing on $nodeName", nodeWrite.contains("!newData.exists()"))
            assertTrue("Host authority missing on $nodeName", nodeWrite.contains("meta/hostId').val() === auth.uid"))
        }
    }

    @Test
    fun `all strict object nodes reject unknown fields and explicitly declare permitted keys`() {
        val rules = loadRulesRoot()
        val room = rules["rooms"]!!.jsonObject["\$roomCode"]!!.jsonObject

        val guardedNodes: List<Pair<JsonObject, List<String>>> =
            listOf(
                room to listOf("meta", "users", "joinRequests", "playback", "buffering", "bufferSignal", "suggestions", "blocked", "kicked"),
                room["meta"]!!.jsonObject to listOf("hostId", "createdAt", "expiresAt", "lastActiveAt", "isClosed", "autoApproveJoins", "autoApproveSuggestions"),
                room["users"]!!.jsonObject["\$uid"]!!.jsonObject to listOf("userId", "username", "isHost", "isConnected", "joinedAt", "lastSeen"),
                room["joinRequests"]!!.jsonObject["\$uid"]!!.jsonObject to listOf("userId", "username", "status", "reason", "requestedAt"),
                room["playback"]!!.jsonObject to listOf("action", "trackId", "trackInfo", "position", "isPlaying", "queue", "queueTitle", "volume", "serverTime", "revision", "updatedBy"),
                room["playback"]!!.jsonObject["trackInfo"]!!.jsonObject to listOf("id", "title", "artist", "album", "duration", "thumbnail", "suggestedBy"),
                room["playback"]!!.jsonObject["queue"]!!.jsonObject["\$index"]!!.jsonObject to listOf("id", "title", "artist", "album", "duration", "thumbnail", "suggestedBy"),
                room["buffering"]!!.jsonObject["\$uid"]!!.jsonObject to listOf("trackId", "readyAt"),
                room["bufferSignal"]!!.jsonObject to listOf("trackId", "completedAt"),
                room["suggestions"]!!.jsonObject["\$suggestionId"]!!.jsonObject to listOf("suggestionId", "fromUserId", "fromUsername", "status", "reason", "createdAt", "trackInfo"),
                room["suggestions"]!!.jsonObject["\$suggestionId"]!!.jsonObject["trackInfo"]!!.jsonObject to listOf("id", "title", "artist", "album", "duration", "thumbnail", "suggestedBy"),
                room["blocked"]!!.jsonObject["\$uid"]!!.jsonObject to listOf("userId", "blockedAt"),
                room["kicked"]!!.jsonObject["\$uid"]!!.jsonObject to listOf("reason", "kickedAt"),
            )

        guardedNodes.forEach { (node, expectedKeys) ->
            val other = node["\$other"]?.jsonObject
            assertNotNull("Expected \$other deny rule on node with keys $expectedKeys", other)
            assertEquals(false, other!![".validate"]?.jsonPrimitive?.booleanOrNull)
            expectedKeys.forEach { key ->
                assertTrue("Expected sibling key '$key' before \$other rule", node.containsKey(key))
            }
        }
    }

    @Test
    fun `firebase json configures database rules path`() {
        val firebaseJson = Json.parseToJsonElement(resolveProjectFile("firebase.json").readText()).jsonObject
        val databaseConfig = firebaseJson["database"]?.jsonObject
        assertNotNull(databaseConfig)
        assertEquals("database.rules.json", databaseConfig!!["rules"]?.jsonPrimitive?.content)
    }

    @Test
    fun `room root denies broad read while approved participants can read only permitted nodes and never private moderation data`() {
        val rules = loadRulesRoot()
        val room = rules["rooms"]!!.jsonObject["\$roomCode"]!!.jsonObject

        // Broad rooms/$roomCode read/write must NOT exist (room.get() must be denied)
        assertFalse("rooms/\$roomCode must not define .read", room.containsKey(".read"))
        assertFalse("rooms/\$roomCode must not define .write", room.containsKey(".write"))

        // Permitted participant-readable snapshot/room nodes
        assertTrue(room["meta"]!!.jsonObject[".read"]!!.jsonPrimitive.content.contains("users').child(auth.uid).exists()"))
        assertTrue(room["users"]!!.jsonObject[".read"]!!.jsonPrimitive.content.contains("data.child(auth.uid).exists()"))
        assertTrue(room["playback"]!!.jsonObject[".read"]!!.jsonPrimitive.content.contains("users').child(auth.uid).exists()"))
        assertTrue(room["buffering"]!!.jsonObject[".read"]!!.jsonPrimitive.content.contains("users').child(auth.uid).exists()"))
        assertTrue(room["bufferSignal"]!!.jsonObject[".read"]!!.jsonPrimitive.content.contains("users').child(auth.uid).exists()"))
        assertTrue(room["suggestions"]!!.jsonObject[".read"]!!.jsonPrimitive.content.contains("users').child(auth.uid).exists()"))

        // Private moderation collections must remain strictly host-only at collection level
        listOf("joinRequests", "blocked", "kicked").forEach { moderationNode ->
            val parentRead = room[moderationNode]!!.jsonObject[".read"]!!.jsonPrimitive.content
            assertTrue("$moderationNode collection read must require host", parentRead.contains("meta/hostId').val() === auth.uid"))
            assertFalse("$moderationNode collection read must not allow arbitrary participants", parentRead.contains("users').child(auth.uid).exists()"))

            val childRead = room[moderationNode]!!.jsonObject["\$uid"]!!.jsonObject[".read"]!!.jsonPrimitive.content
            assertTrue("$moderationNode/\$uid read must allow only self or host", childRead.contains("\$uid === auth.uid"))
            assertTrue("$moderationNode/\$uid read must allow host", childRead.contains("meta/hostId').val() === auth.uid"))
            assertFalse("$moderationNode/\$uid read must not allow other room participants", childRead.contains("users').child(auth.uid).exists()"))
        }
    }

    @Test
    fun `observePendingJoin uses scoped fetchSnapshotInternal instead of broad room get`() {
        val backendSource =
            resolveProjectFile("app/src/gms/kotlin/com/metrolist/music/listentogether/FirebaseRealtimeDatabaseBackend.kt").readText()

        val observeStart = backendSource.indexOf("override fun observePendingJoin(")
        assertTrue("observePendingJoin not found", observeStart >= 0)
        val observeEnd = backendSource.indexOf("override suspend fun cancelJoinRequest(", observeStart)
        assertTrue("cancelJoinRequest marker not found", observeEnd > observeStart)
        val observeBody = backendSource.substring(observeStart, observeEnd)

        assertTrue(
            "observePendingJoin must use fetchSnapshotInternal(room, roomCode)",
            observeBody.contains("fetchSnapshotInternal(room, roomCode)"),
        )
        assertFalse(
            "observePendingJoin must not call broad room.get()",
            observeBody.contains("room.get()"),
        )
        assertFalse(
            "observePendingJoin must not parse full room root snapshots",
            observeBody.contains("parseRoomSnapshot("),
        )

        val fetchStart = backendSource.indexOf("private suspend fun fetchSnapshotInternal(")
        assertTrue("fetchSnapshotInternal not found", fetchStart >= 0)
        val fetchEnd = backendSource.indexOf("private fun parseMeta(", fetchStart)
        assertTrue("parseMeta marker not found", fetchEnd > fetchStart)
        val fetchBody = backendSource.substring(fetchStart, fetchEnd)

        assertTrue(fetchBody.contains("room.child(META_NODE).get()"))
        assertTrue(fetchBody.contains("room.child(USERS_NODE).get()"))
        assertTrue(fetchBody.contains("room.child(PLAYBACK_NODE).get()"))
        assertFalse(fetchBody.contains("JOIN_REQUESTS_NODE"))
        assertFalse(fetchBody.contains("BLOCKED_NODE"))
        assertFalse(fetchBody.contains("KICKED_NODE"))
    }
}
