package io.github.norobb.longcut.nav

/** Where the guidance can be seen right now: only where it cannot, a turn may pop up as a notification. */
object Seen {
    /** The app fills the phone's screen. */
    @Volatile var phone = false
    /** A car is connected, and the app is what it shows. */
    @Volatile var connected = false
    @Volatile var car = false
}

/** A new turn pops up in the car while another app is in front there, and nowhere else. */
fun popsUp(newTurn: Boolean, connected: Boolean, inCar: Boolean) = newTurn && connected && !inCar
