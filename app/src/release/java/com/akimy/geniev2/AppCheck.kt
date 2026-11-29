package com.akimy.geniev2

import com.google.firebase.appcheck.playintegrity.PlayIntegrityAppCheckProviderFactory

internal fun appCheckProvider() = PlayIntegrityAppCheckProviderFactory.getInstance()
