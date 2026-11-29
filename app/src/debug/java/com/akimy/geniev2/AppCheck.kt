package com.akimy.geniev2

import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory

internal fun appCheckProvider() = DebugAppCheckProviderFactory.getInstance()
