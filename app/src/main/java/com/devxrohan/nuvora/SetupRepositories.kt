package com.devxrohan.nuvora

import android.content.res.AssetManager

internal fun setupRepositories(assets: AssetManager): List<SetupRepository> =
    assets.open("setup-repositories.json").bufferedReader().use { parseSetupRepositories(it.readText()) }
