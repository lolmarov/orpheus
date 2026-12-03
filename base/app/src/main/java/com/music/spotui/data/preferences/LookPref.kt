package com.music.spotui.data.preferences

/*
 * The app's look: Classic (today's) or Immersive, picked during the onboarding.
 */

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** The two looks. [CLASSIC] is the default, so nothing changes for anyone who has not chosen. */
enum class Look {
    CLASSIC, IMMERSIVE;

    companion object {
        fun of(name: String?): Look = entries.firstOrNull { it.name == name } ?: CLASSIC
    }
}

object LookPref {
    /** Classic look is the only interface used. */
    val look: Look = Look.CLASSIC

    fun set(c: Context, value: Look) = Unit

    fun isChosen(c: Context): Boolean = true
    fun setChosen(c: Context) = Unit

    fun isOffered(c: Context): Boolean = true
    fun setOffered(c: Context) = Unit
    fun clearOffered(c: Context) = Unit
}
