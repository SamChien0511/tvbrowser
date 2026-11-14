package com.tvbrowser.remote

import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.ViewGroup
import android.view.Window
import com.tvbrowser.databinding.DialogQrInputBinding

/**
 * TV dialog displaying the local HTTP server's LAN URL as both a scannable QR code and readable text.
 */
class QrInputDialog(
    context: Context,
    private val serverUrl: String
) : Dialog(context) {

    private lateinit var binding: DialogQrInputBinding
    private var qrBitmap: Bitmap? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        binding = DialogQrInputBinding.inflate(layoutInflater)
        setContentView(binding.root)

        window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }

        binding.tvServerUrl.text = serverUrl
        qrBitmap = runCatching { QrCodeGenerator.generateBitmap(serverUrl, sizePx = 440) }.getOrNull()
        qrBitmap?.let { binding.ivQrCode.setImageBitmap(it) }

        binding.btnClose.setOnClickListener { dismiss() }
        binding.btnClose.post { binding.btnClose.requestFocus() }
    }

    fun updateStatus(statusText: String) {
        if (::binding.isInitialized) {
            binding.tvQrStatus.text = statusText
        }
    }

    override fun onDetachedFromWindow() {
        qrBitmap?.recycle()
        qrBitmap = null
        super.onDetachedFromWindow()
    }
}
