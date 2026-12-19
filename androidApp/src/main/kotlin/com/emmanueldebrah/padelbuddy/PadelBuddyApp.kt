package com.emmanueldebrah.padelbuddy

import android.app.Application

class PadelBuddyApp : Application() {
    val graph: AppGraph by lazy { createAppGraph(this) }
}
