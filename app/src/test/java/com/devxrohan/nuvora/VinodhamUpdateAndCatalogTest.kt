package com.devxrohan.nuvora

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VinodhamUpdateAndCatalogTest {

    @Test
    fun detectDeviceAbi_selects64BitWhenArm64Present() {
        assertEquals("arm64-v8a", VinodhamUpdate.detectDeviceAbi(arrayOf("arm64-v8a")))
        assertEquals("armeabi-v7a", VinodhamUpdate.detectDeviceAbi(emptyArray()))
        assertEquals("armeabi-v7a", VinodhamUpdate.detectDeviceAbi(arrayOf("x86_64")))
    }

    @Test
    fun shouldOfferUpdate_respectsEnabledHttpsAndVersionCode() {
        val valid = VinodhamUpdateInfo(
            code = 152,
            name = "1.2.0",
            url = "https://github.com/chitnadu-web/Vinodham/releases/download/build-152/Vinodham-64bit.apk",
            notes = "Security release",
            enabled = true,
        )
        assertTrue(VinodhamUpdate.shouldOfferUpdate(valid, installedVersionCode = 151))
        assertFalse(VinodhamUpdate.shouldOfferUpdate(valid, installedVersionCode = 152))
        assertFalse(VinodhamUpdate.shouldOfferUpdate(valid.copy(enabled = false), installedVersionCode = 151))
        assertFalse(VinodhamUpdate.shouldOfferUpdate(valid.copy(url = "http://example.com/app.apk"), installedVersionCode = 151))
    }

    @Test
    fun isMandatoryUpdate_triggersOnMandatoryFlagOrBelowMinSupportedVersion() {
        val base = VinodhamUpdateInfo(
            code = 155,
            name = "1.3.0",
            url = "https://example.com/Vinodham-32bit.apk",
            notes = "",
            abi = "armeabi-v7a",
            minSupportedVersion = 150,
            mandatory = false,
            enabled = true,
        )
        assertFalse(VinodhamUpdate.isMandatoryUpdate(base, installedVersionCode = 151))
        assertTrue(VinodhamUpdate.isMandatoryUpdate(base, installedVersionCode = 149))
        assertTrue(VinodhamUpdate.isMandatoryUpdate(base.copy(mandatory = true), installedVersionCode = 151))
        assertFalse(VinodhamUpdate.isMandatoryUpdate(base.copy(enabled = false, mandatory = true), installedVersionCode = 149))
    }

    @Test
    fun resolveApkUrl_swapsKnownFilenamesByAbi() {
        val base = "https://github.com/chitnadu-web/Vinodham/releases/download/build-152/Vinodham-64bit.apk"
        assertEquals(
            "https://github.com/chitnadu-web/Vinodham/releases/download/build-152/Vinodham-32bit.apk",
            VinodhamUpdate.resolveApkUrl(base, "armeabi-v7a"),
        )
        assertEquals(base, VinodhamUpdate.resolveApkUrl(base, "arm64-v8a"))
        val custom = "https://cdn.example.com/custom-release.apk"
        assertEquals(custom, VinodhamUpdate.resolveApkUrl(custom, "armeabi-v7a"))
    }
}
