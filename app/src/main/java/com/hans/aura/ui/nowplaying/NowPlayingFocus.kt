package com.hans.aura.ui.nowplaying

import com.hans.aura.ui.common.Dpad
import com.hans.aura.ui.common.Edge
import com.hans.aura.ui.common.FocusId

internal class NowPlayingFocus(
    private val focus: PlayerFocus,
    hasTrack: Boolean,
    hasProvider: Boolean,
    hasAlbum: Boolean,
    hasArtist: Boolean,
    private val lyrics: Boolean,
    private val hasPeek: Boolean,
    private val lyricEntry: FocusId?,
    private val timingEntry: FocusId?,
    hasVolume: Boolean = false
) {
    private val header = buildList {
        addAll(listOf("back", "queue"))
        if (hasTrack) add("playlist")
        if (hasProvider) add("provider")
        add("lyrics")
    }
    private val details = buildList {
        if (hasAlbum) add("album")
        if (hasArtist) add("artist")
        add("seek")
    }
    private val transport = listOf("previous", "rewind", "play", "forward", "next")
    private val toggles = buildList {
        addAll(listOf("shuffle", "repeat"))
        if (hasTrack) addAll(listOf("favorite", "radio"))
        add("dim")
        if (hasVolume) add("volume")
    }

    fun eligible(key: String) = key in header || (!lyrics && (key in details || key in transport || key in toggles))

    fun edge(key: String, direction: Dpad): Edge {
        val lateral = when (direction) {
            Dpad.Left -> -1
            Dpad.Right -> 1
            else -> 0
        }
        return when (key) {
            in header -> when {
                lateral != 0 -> focus.move(header.neighbor(key, lateral))
                direction != Dpad.Down -> Edge.Stay
                !lyrics -> focus.move(details.first())
                else -> (if (key == "playlist" || key == "provider") timingEntry ?: lyricEntry else lyricEntry)
                    ?.let { Edge.Move(it) } ?: Edge.Stay
            }
            in details -> when {
                key == "seek" && lateral != 0 -> Edge.DelegateToSystem
                direction == Dpad.Up -> focus.move(details.neighbor(key, -1) ?: "queue")
                direction == Dpad.Down -> focus.move(details.neighbor(key, 1) ?: "play")
                else -> Edge.Stay
            }
            in transport -> when {
                lateral != 0 -> focus.move(transport.neighbor(key, lateral))
                direction == Dpad.Up -> focus.move("seek")
                direction == Dpad.Down -> focus.move(when (key) {
                    "previous", "play" -> "shuffle"
                    "rewind" -> "repeat"
                    "forward" -> if ("radio" in toggles) "radio" else "dim"
                    else -> "dim"
                })
                else -> Edge.Stay
            }
            in toggles -> when {
                lateral != 0 -> focus.move(toggles.neighbor(key, lateral))
                direction == Dpad.Up -> focus.move(when (key) {
                    "shuffle" -> "play"
                    "repeat" -> "rewind"
                    "favorite" -> "play"
                    "radio" -> "forward"
                    else -> "next"
                })
                direction == Dpad.Down && hasPeek && (key == "shuffle" || key == "repeat") -> Edge.Run("peek")
                else -> Edge.Stay
            }
            else -> Edge.Stay
        }
    }
}
