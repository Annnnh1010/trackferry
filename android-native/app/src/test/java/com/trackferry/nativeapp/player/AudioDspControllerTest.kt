package com.trackferry.nativeapp.player

import com.trackferry.nativeapp.core.EqPresets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioDspControllerTest {

    @Test
    fun `auto preamp follows summed filter response like the native engine`() {
        // 参考值来自原生引擎 tf_dsp::auto_preamp_db，两边必须一致
        fun auto(id: String) = EqPresets.presets.first { it.id == id }.let {
            EqPresets.autoPreampDb(EqPresets.toBands(it.gainsDb), EqPresets.presetStereoWidth(id), EqPresets.presetBassBoost(id))
        }
        assertEquals(-11.6429f, auto("bass"), 0.01f)
        assertEquals(-7.6906f, auto("electronic"), 0.01f)
        assertEquals(-4.8610f, auto("rock"), 0.01f)
        assertEquals(-5.2442f, auto("classical"), 0.01f)
        assertEquals(-6.2246f, auto("stereo"), 0.01f)

        val flat = EqPresets.toBands(EqPresets.presets.first { it.id == "flat" }.gainsDb)
        assertEquals(0f, EqPresets.autoPreampDb(flat), 0.001f)
    }

    @Test
    fun `preset selection bypass toggle and reset update eq state cleanly`() {
        val dsp = AudioDspController()
        dsp.selectPreset("stereo")
        assertEquals("stereo", dsp.eqState.value.presetId)
        assertTrue(dsp.eqState.value.stereoWidth > 0.5f)

        dsp.updateBandGain(2, 5.2f)
        assertEquals("custom", dsp.eqState.value.presetId)
        assertEquals(5.0f, dsp.eqState.value.bands[2].gainDb, 0.01f)

        dsp.toggleBypass()
        assertTrue(dsp.eqState.value.bypassed)
        dsp.toggleBypass()
        assertFalse(dsp.eqState.value.bypassed)

        dsp.setBalance(0.02f)
        assertEquals("tiny balance should snap to center", 0f, dsp.eqState.value.balance, 0.001f)
        dsp.setBalance(-0.4f)
        assertEquals(-0.4f, dsp.eqState.value.balance, 0.001f)

        dsp.setPreampDb(6f)
        dsp.selectPreset("flat")
        assertFalse(dsp.eqState.value.active)
        assertEquals(0f, dsp.eqState.value.preampDb, 0f)

        dsp.resetFlat()
        assertEquals("flat", dsp.eqState.value.presetId)
        assertEquals(0f, dsp.eqState.value.balance, 0.001f)
        assertEquals(0f, dsp.eqState.value.bassBoost, 0.001f)
        assertEquals(0f, dsp.eqState.value.stereoWidth, 0.001f)
        assertTrue(dsp.eqState.value.bands.all { it.gainDb == 0f })
    }
}
