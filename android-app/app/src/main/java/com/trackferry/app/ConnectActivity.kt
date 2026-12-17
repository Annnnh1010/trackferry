package com.trackferry.app

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * 第一次打开时问一句服务器在哪，之后就再也不出现。
 *
 * 只有一台自己的服务，没有账号也没有注册，所以这里只做一件事：确认地址通，然后交出去。
 */
class ConnectActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 已经连过就直接进网页层，这一页不该再闪一下。
        Server.get(this)?.let { base ->
            openWeb(base)
            finish()
            return
        }

        val pad = (16 * resources.displayMetrics.density).toInt()
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad * 2, pad * 6, pad * 2, pad * 2)
        }
        val title = TextView(this).apply {
            text = getString(R.string.connect_title)
            textSize = 22f
        }
        val input = EditText(this).apply {
            hint = getString(R.string.connect_hint)
            setSingleLine()
            textSize = 17f
        }
        val action = Button(this).apply { text = getString(R.string.connect_action) }
        val status = TextView(this).apply { textSize = 13f }
        val spinner = ProgressBar(this).apply { visibility = ProgressBar.GONE }

        column.addView(title)
        column.addView(input, LinearLayout.LayoutParams(-1, -2).apply { topMargin = pad })
        column.addView(action, LinearLayout.LayoutParams(-1, -2).apply { topMargin = pad })
        column.addView(status, LinearLayout.LayoutParams(-1, -2).apply { topMargin = pad / 2 })
        column.addView(spinner)
        setContentView(column)

        fun attempt() {
            val base = Server.normalize(input.text.toString()) ?: run {
                status.text = getString(R.string.connect_failed)
                return
            }
            action.isEnabled = false
            spinner.visibility = ProgressBar.VISIBLE
            status.text = getString(R.string.connect_checking)
            lifecycleScope.launch {
                val ok = withContext(Dispatchers.IO) { reachable(base) }
                spinner.visibility = ProgressBar.GONE
                action.isEnabled = true
                if (ok) {
                    Server.set(this@ConnectActivity, base)
                    openWeb(base)
                    finish()
                } else {
                    status.text = getString(R.string.connect_failed)
                }
            }
        }

        action.setOnClickListener { attempt() }
    }

    private fun openWeb(base: String) {
        startActivity(Intent(this, WebActivity::class.java).putExtra(WebActivity.EXTRA_BASE, base))
    }

    /** 只问一句「你自己告诉我你是谁」：服务端的 /healthz/live 不需要登录。 */
    private fun reachable(base: String): Boolean = try {
        val conn = (URL("$base/healthz/live").openConnection() as HttpURLConnection).apply {
            connectTimeout = 5000
            readTimeout = 5000
            requestMethod = "GET"
        }
        conn.responseCode in 200..399
    } catch (_: Exception) {
        // 老版本没有这个端点也不要紧：能连上端口就算过。
        try {
            val conn = (URL("$base/").openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
            }
            conn.responseCode in 200..399
        } catch (_: Exception) {
            false
        }
    } finally {
        Unit
    }
}
