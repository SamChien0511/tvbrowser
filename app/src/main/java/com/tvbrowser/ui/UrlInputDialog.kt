package com.tvbrowser.ui

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import com.tvbrowser.databinding.DialogUrlInputBinding

/**
 * TV-friendly dialog allowing direct URL or search query entry via on-screen or hardware keyboard.
 */
class UrlInputDialog(
    context: Context,
    private val initialUrl: String?,
    private val onSubmit: (String) -> Unit
) : Dialog(context) {

    private lateinit var binding: DialogUrlInputBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        binding = DialogUrlInputBinding.inflate(layoutInflater)
        setContentView(binding.root)

        window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        }

        val prefill = initialUrl?.takeUnless { it == "about:blank" }.orEmpty()
        binding.etUrlInput.setText(prefill)
        binding.etUrlInput.setSelection(prefill.length)

        binding.etUrlInput.setOnEditorActionListener { _, actionId, event ->
            val isGoAction = actionId == EditorInfo.IME_ACTION_GO ||
                actionId == EditorInfo.IME_ACTION_DONE ||
                (event?.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_ENTER)
            if (isGoAction) {
                submitCurrentText()
                true
            } else {
                false
            }
        }

        binding.btnGo.setOnClickListener { submitCurrentText() }
        binding.btnCancel.setOnClickListener { dismiss() }

        binding.etUrlInput.post { binding.etUrlInput.requestFocus() }
    }

    private fun submitCurrentText() {
        val text = binding.etUrlInput.text?.toString()?.trim().orEmpty()
        if (text.isNotEmpty()) {
            onSubmit(text)
            dismiss()
        }
    }
}
