package com.pwrd.sample

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
import com.pwrd.util.ChannelUtil

class MainActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val padding = (16 * resources.displayMetrics.density).toInt()
        val text = TextView(this).apply {
            textSize = 18f
            text = buildString {
                appendLine("渠道: ${ChannelUtil.getChannel(this@MainActivity, "DEFAULT")}")
                appendLine("扩展信息: ${ChannelUtil.getExtraInfo(this@MainActivity)}")
                appendLine("系统版本: Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            }
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding * 3, padding, padding)
            fitsSystemWindows = true
            addView(text)
        }
        setContentView(root)
    }
}
