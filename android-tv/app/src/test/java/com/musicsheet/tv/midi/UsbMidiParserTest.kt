package com.musicsheet.tv.midi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbMidiParserTest {

    private fun parse(bytes: IntArray, holtek: Boolean = true): UsbMidiReader.Event? =
        parseUsbMidiPacket(
            cin = bytes[0] and 0x0F,
            status = bytes[1],
            d1 = bytes[2],
            d2 = bytes[3],
            raw = ByteArray(4) { bytes[it].toByte() },
            tUsbNanos = 1L,
            allowHoltekQuirk = holtek,
        )

    // ── 标准包(cin=9 按下/0 力度松开,cin=8 松开) ──

    @Test fun standardNoteOn() {
        val ev = parse(intArrayOf(0x09, 0x90, 60, 127)) as UsbMidiReader.Event.NoteOn
        assertEquals(60, ev.note); assertEquals(127, ev.velocity)
    }

    @Test fun standardNoteOnVelocityZeroIsNoteOff() {
        val ev = parse(intArrayOf(0x09, 0x90, 60, 0)) as UsbMidiReader.Event.NoteOff
        assertEquals(60, ev.note)
    }

    @Test fun standardNoteOff() {
        val ev = parse(intArrayOf(0x08, 0x80, 62, 64)) as UsbMidiReader.Event.NoteOff
        assertEquals(62, ev.note)
    }

    @Test fun standardControlChange() {
        val ev = parse(intArrayOf(0x0B, 0xB0, 123, 0)) as UsbMidiReader.Event.ControlChange
        assertEquals(123, ev.controller)
    }

    // ── HOLTEK 非标准模式(cin=3..6):实测 note=byte1, velocity=byte2 ──

    @Test fun holtekQuirkNoteOnUsesByte1NotByte3() {
        // 实测抓包:[03 3C 7F 3E] 实际按下的是 C4(60),不是 byte3(62)
        val ev = parse(intArrayOf(0x03, 0x3C, 0x7F, 0x3E)) as UsbMidiReader.Event.NoteOn
        assertEquals(60, ev.note); assertEquals(127, ev.velocity)
    }

    @Test fun holtekQuirkNoteOnOtherNote() {
        // 实测抓包:[04 4A 7F 3E] → 实际按下 A4(74)
        val ev = parse(intArrayOf(0x04, 0x4A, 0x7F, 0x3E)) as UsbMidiReader.Event.NoteOn
        assertEquals(74, ev.note)
    }

    @Test fun holtekQuirkNoteOffVelocityZero() {
        val ev = parse(intArrayOf(0x04, 0x4F, 0x00, 0x4B)) as UsbMidiReader.Event.NoteOff
        assertEquals(79, ev.note)
    }

    @Test fun holtekQuirkStatusLeakedVelocityClamped() {
        // [04 40 90 4F] 的 byte2=0x90(status 泄漏),仍视作按下 E4(64) 而不是丢弃
        val ev = parse(intArrayOf(0x04, 0x40, 0x90, 0x4F)) as UsbMidiReader.Event.NoteOn
        assertEquals(64, ev.note); assertEquals(127, ev.velocity)
    }

    @Test fun holtekQuirkIgnoresRedundantCin7() {
        // cin=7 包 [07 7F 90 xx] 的 byte3 是旧音,必须忽略(旧实现误解析会导致串音/残留)
        assertNull(parse(intArrayOf(0x07, 0x7F, 0x90, 0x40)))
    }

    @Test fun quirkDisabledForNonHoltekDevices() {
        // 标准设备上的 cin=3/4 是 System Common/SysEx 起始,不能当音符解析
        assertNull(parse(intArrayOf(0x03, 0x3C, 0x7F, 0x3E), holtek = false))
        assertNull(parse(intArrayOf(0x04, 0x4A, 0x7F, 0x3E), holtek = false))
    }

    @Test fun quirkIgnoresOutOfPianoRange() {
        assertNull(parse(intArrayOf(0x03, 0x7F, 0x7F, 0x00)))
        assertNull(parse(intArrayOf(0x03, 0x0A, 0x7F, 0x00)))
    }

    @Test fun ignoreOtherCin() {
        assertNull(parse(intArrayOf(0x00, 0x90, 60, 127)))
        assertNull(parse(intArrayOf(0x0F, 0xF0, 0, 0)))
    }
}
