package com.example.datapad.tools

/** Pure helpers for the Wi-Fi and Bluetooth scanners. Unit-tested. */
object RadioMath {

    /** The Wi-Fi channel for a centre frequency in MHz, or 0 if it is not on a known band. */
    fun channel(mhz: Int): Int = when {
        mhz == 2484 -> 14
        mhz in 2412..2472 -> (mhz - 2407) / 5
        mhz in 5160..5885 -> (mhz - 5000) / 5
        mhz in 5955..7115 -> (mhz - 5950) / 5 // 6 GHz
        mhz in 58320..70200 -> (mhz - 56160) / 2160 // 60 GHz
        else -> 0
    }

    fun band(mhz: Int): String = when {
        mhz < 3000 -> "2.4"
        mhz < 5925 -> "5"
        mhz < 7200 -> "6"
        else -> "60"
    }

    /** The strongest security a scan result's capabilities string advertises. */
    fun security(caps: String): String {
        val c = caps.uppercase()
        return when {
            "SAE" in c || "WPA3" in c -> if ("EAP" in c) "WPA3-E" else "WPA3"
            "OWE" in c -> "OWE"
            "WPA2" in c || "RSN" in c -> if ("EAP" in c) "WPA2-E" else "WPA2"
            "WPA" in c -> if ("EAP" in c) "WPA-E" else "WPA"
            "WEP" in c -> "WEP"
            else -> "OPEN"
        }
    }

    /** 0-4 bars for a signal in dBm, as phones usually draw them. */
    fun bars(rssi: Int): Int = when {
        rssi >= -55 -> 4
        rssi >= -66 -> 3
        rssi >= -77 -> 2
        rssi >= -88 -> 1
        else -> 0
    }

    /** A few Bluetooth SIG company identifiers seen everywhere, for naming beacons. */
    fun company(id: Int): String? = when (id) {
        0x004C -> "APPLE"
        0x0006 -> "MICROSOFT"
        0x0075 -> "SAMSUNG"
        0x00E0 -> "GOOGLE"
        0x0059 -> "NORDIC"
        0x0087 -> "GARMIN"
        0x0157 -> "HUAMI"
        0x038F -> "XIAOMI"
        0x0499 -> "RUUVI"
        0x0171 -> "AMAZON"
        0x02E5 -> "ESPRESSIF"
        0x000F -> "BROADCOM"
        0x00D2 -> "DIALOG"
        0x0131 -> "CYPRESS"
        0x000D -> "TI"
        0x01DA -> "LOGITECH"
        0x0310 -> "SGL ITALIA"
        else -> null
    }
}
