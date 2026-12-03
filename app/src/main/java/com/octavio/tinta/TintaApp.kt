package com.octavio.tinta

import android.app.Application

/** Lo que tiene que estar antes de cualquier pantalla, aunque la app vuelva directo a una nota. */
class TintaApp : Application() {
    override fun onCreate() {
        super.onCreate()
        SideBySide.install(this)
    }
}
