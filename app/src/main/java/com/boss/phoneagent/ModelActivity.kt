package com.boss.phoneagent

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Button

/** One-button import of a .litertlm model file into private storage. */
class ModelActivity : Activity() {
    private lateinit var button: Button

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        button = Button(this)
        button.text = if (LocalLlm.modelFile(this).exists()) "Model ready ✓ (tap to replace)"
            else "Select .litertlm model file"
        button.setOnClickListener {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 1)
        }
        setContentView(button)
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        val uri = data?.data ?: return
        button.isEnabled = false
        button.text = "Copying… keep this screen open"
        Thread {
            val ok = try {
                val tmp = java.io.File(filesDir, "brain.tmp")
                contentResolver.openInputStream(uri)!!.use { i -> tmp.outputStream().use { i.copyTo(it) } }
                tmp.renameTo(LocalLlm.modelFile(this))
            } catch (_: Exception) { false }
            runOnUiThread {
                LocalLlm.reload = true
                button.isEnabled = true
                button.text = if (ok) "Model ready ✓" else "Copy failed, tap to retry"
            }
        }.start()
    }
}
