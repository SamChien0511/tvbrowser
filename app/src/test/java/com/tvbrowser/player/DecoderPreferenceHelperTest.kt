package com.tvbrowser.player

import androidx.media3.common.PlaybackException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DecoderPreferenceHelperTest {

    @Test
    fun `detects standard Android software video codecs`() {
        assertTrue(DecoderPreferenceHelper.isSoftwareCodecName("OMX.google.h264.decoder"))
        assertTrue(DecoderPreferenceHelper.isSoftwareCodecName("c2.android.avc.decoder"))
        assertTrue(DecoderPreferenceHelper.isSoftwareCodecName("OMX.ffmpeg.h264.decoder"))
        assertTrue(DecoderPreferenceHelper.isSoftwareCodecName("c2.vendor.sw.avc"))
    }

    @Test
    fun `does not misclassify hardware video codecs as software`() {
        assertFalse(DecoderPreferenceHelper.isSoftwareCodecName("OMX.MS.AVC.Decoder"))
        assertFalse(DecoderPreferenceHelper.isSoftwareCodecName("OMX.amlogic.avc.decoder.awesome"))
        assertFalse(DecoderPreferenceHelper.isSoftwareCodecName("c2.mtk.avc.decoder"))
        assertFalse(DecoderPreferenceHelper.isSoftwareCodecName(null))
        assertFalse(DecoderPreferenceHelper.isSoftwareCodecName(""))
    }

    @Test
    fun `triggers software fallback only for decoding and codec init errors`() {
        assertTrue(DecoderPreferenceHelper.shouldFallbackToSoftware(PlaybackException.ERROR_CODE_DECODING_FAILED))
        assertTrue(DecoderPreferenceHelper.shouldFallbackToSoftware(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED))
        assertTrue(DecoderPreferenceHelper.shouldFallbackToSoftware(PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED))

        assertFalse(DecoderPreferenceHelper.shouldFallbackToSoftware(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
        assertFalse(DecoderPreferenceHelper.shouldFallbackToSoftware(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS))
    }
}
