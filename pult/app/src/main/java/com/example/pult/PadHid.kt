package com.example.pult

/**
 * Геймпад для телефона в виде стандартного HID: описание устройства и упаковка состояния.
 * Кнопки и оси — как Android требует от совместимых геймпадов: правый стик Z/RZ, курки BRAKE/GAS, крестовина — hat.
 */
object PadHid {
    private fun b(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    val DESC = b(
        0x05, 0x01, 0x09, 0x05, 0xA1, 0x01,                                           // Generic Desktop, Gamepad
        0x05, 0x09, 0x19, 0x01, 0x29, 0x10, 0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95, 0x10, 0x81, 0x02,  // 16 кнопок
        0x05, 0x01, 0x09, 0x39, 0x15, 0x00, 0x25, 0x07, 0x35, 0x00, 0x46, 0x3B, 0x01, 0x65, 0x14,
        0x75, 0x04, 0x95, 0x01, 0x81, 0x42,                                           // крестовина (8 — отпущена)
        0x65, 0x00, 0x45, 0x00, 0x75, 0x04, 0x95, 0x01, 0x81, 0x03,                   // добивка до байта
        0x09, 0x30, 0x09, 0x31, 0x09, 0x32, 0x09, 0x35, 0x15, 0x00, 0x27, 0xFF, 0xFF, 0x00, 0x00,
        0x75, 0x10, 0x95, 0x04, 0x81, 0x02,                                           // X, Y, Z, Rz — по 16 бит
        0x05, 0x02, 0x09, 0xC5, 0x09, 0xC4, 0x15, 0x00, 0x26, 0xFF, 0x00,
        0x75, 0x08, 0x95, 0x02, 0x81, 0x02,                                           // курки: тормоз (L2), газ (R2)
        0xC0
    )

    // номер кнопки HID − 1
    const val A = 0; const val B = 1; const val X = 3; const val Y = 4; const val L1 = 6; const val R1 = 7
    const val L2 = 8; const val R2 = 9; const val SELECT = 10; const val START = 11; const val MODE = 12
    const val THUMBL = 13; const val THUMBR = 14

    /** Состояние геймпада: стики −1…1, курки 0…1, крестовина −1/0/1. */
    class State {
        var buttons = 0
        var hatX = 0; var hatY = 0
        var keyX = 0; var keyY = 0          // крестовина, пришедшая кнопками
        var x = 0f; var y = 0f; var z = 0f; var rz = 0f
        var lt = 0f; var rt = 0f

        fun button(n: Int, down: Boolean) { buttons = if (down) buttons or (1 shl n) else buttons and (1 shl n).inv() }
        private fun on(n: Int) = buttons and (1 shl n) != 0

        fun report(): ByteArray {
            val r = ByteArray(13)
            r[0] = buttons.toByte(); r[1] = (buttons shr 8).toByte()
            r[2] = hat(if (hatX != 0) hatX else keyX, if (hatY != 0) hatY else keyY).toByte()
            var i = 3
            for (v in floatArrayOf(x, y, z, rz)) {
                val u = ((v.coerceIn(-1f, 1f) + 1f) * 32767.5f + 0.5f).toInt().coerceIn(0, 65535)
                r[i++] = u.toByte(); r[i++] = (u shr 8).toByte()
            }
            // у части геймпадов курки — просто кнопки: игре отдаём и полный ход
            r[11] = trig(lt, on(L2)); r[12] = trig(rt, on(R2))
            return r
        }

        private fun trig(v: Float, key: Boolean) = (maxOf(v.coerceIn(0f, 1f), if (key && v <= 0f) 1f else 0f) * 255f + 0.5f).toInt().toByte()

        private fun hat(x: Int, y: Int) = when {
            y < 0 -> if (x > 0) 1 else if (x < 0) 7 else 0
            y > 0 -> if (x > 0) 3 else if (x < 0) 5 else 4
            x > 0 -> 2
            x < 0 -> 6
            else -> 8
        }
    }
}
