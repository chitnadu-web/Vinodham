package com.devxrohan.nuvora

import android.app.ActivityOptions
import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.core.view.doOnLayout
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class SplashActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.nuvora_activity_splash)
        val spinner = findViewById<View>(R.id.splash_spinner)
        val duration = 220L
        spinner?.animate()?.alpha(1f)?.setDuration(duration)?.start()
        lifecycleScope.launch {
            delay(duration)
            if (!isFinishing && !isDestroyed) {
                val mainIntent = Intent(this@SplashActivity, MainActivity::class.java)
                val started = runCatching {
                    val transition = ActivityOptions.makeCustomAnimation(
                        this@SplashActivity, android.R.anim.fade_in, android.R.anim.fade_out,
                    )
                    startActivity(mainIntent, transition.toBundle())
                }.isSuccess
                if (!started) startActivity(mainIntent)
                finish()
            }
        }
    }
}
