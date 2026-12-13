package io.legado.app.help.readaloud.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 锁住「音高未配置 = 不下发、显式下发过的残留值只能重建引擎清掉」这条语义，否则系统设置里的音高滑杆会被 1f 覆盖。 */
class SystemTtsFileSynthesizerTest {

    @Test
    fun followingSystemAfterExplicitPitchNeedsEngineRebuild() {
        assertTrue(needsPitchReset(pitch = null, appliedPitch = 1.2f))
    }

    @Test
    fun freshEngineKeepsDefaultPitch() {
        assertFalse(needsPitchReset(pitch = null, appliedPitch = -1f))
    }

    @Test
    fun explicitPitchNeverNeedsRebuild() {
        assertFalse(needsPitchReset(pitch = 1f, appliedPitch = -1f))
        assertFalse(needsPitchReset(pitch = 1.2f, appliedPitch = 0.8f))
    }
}
