package top.sunhy.app.bledebugger

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.animation.OvershootInterpolator
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.sunhy.app.bledebugger.databinding.ActivitySplashBinding

/**
 * 极客风格高质感启动舱 Activity
 * 承载雷达 Logo 回弹缩放淡入、自检 Terminal 打字机以及方块光标闪烁动效，
 * 自检完毕后平滑热过渡至 MainActivity 物理销毁自身。
 */
class SplashActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySplashBinding
    private var cursorJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySplashBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // 1. 初始化视图状态，全息隐藏
        binding.ivLogo.alpha = 0f
        binding.ivLogo.scaleX = 0.75f
        binding.ivLogo.scaleY = 0.75f
        binding.tvTitle.alpha = 0f
        binding.clConsole.alpha = 0f
        binding.tvTerminalLog.text = ""

        // 2. 启动首屏联合动效 (Logo + 标题)
        startEntranceAnimations()

        // 3. 运行极客终端诊断跑马灯与方块光标闪烁
        lifecycleScope.launch {
            // 等待 Logo 回弹动画过半后开始淡入控制台舱并自检
            delay(400)
            fadeInConsoleCard()
            simulateTerminalAndLaunch()
        }
    }

    /**
     * 执行 Logo 与 App 标题的联合回弹淡入动效
     */
    private fun startEntranceAnimations() {
        val logoAlpha = ObjectAnimator.ofFloat(binding.ivLogo, View.ALPHA, 0f, 1f)
        val logoScaleX = ObjectAnimator.ofFloat(binding.ivLogo, View.SCALE_X, 0.75f, 1f)
        val logoScaleY = ObjectAnimator.ofFloat(binding.ivLogo, View.SCALE_Y, 0.75f, 1f)

        val titleAlpha = ObjectAnimator.ofFloat(binding.tvTitle, View.ALPHA, 0f, 1f)

        AnimatorSet().apply {
            playTogether(logoAlpha, logoScaleX, logoScaleY, titleAlpha)
            duration = 900
            interpolator = OvershootInterpolator(1.2f) // 机械弹性阻尼回弹
            start()
        }
    }

    /**
     * 渐显诊断命令行卡片舱
     */
    private fun fadeInConsoleCard() {
        ObjectAnimator.ofFloat(binding.clConsole, View.ALPHA, 0f, 1f).apply {
            duration = 350
            start()
        }
    }

    /**
     * 仿真极客诊断终端输出，完成后平滑跳转
     */
    private suspend fun simulateTerminalAndLaunch() {
        val fullText = StringBuilder()
        val logs = listOf(
            ">> Initializing BLE Debugger Tool... [OK]",
            ">> Scanning local radio interfaces... [ACTIVE]",
            ">> Injecting adaptive retry state-machine... [READY]",
            ">> Establishing secure telemetry channel... [SECURE]",
            ">> SYSTEM READY. LAUNCHING CONSOLE..."
        )

        var cursorVisible = true

        // 开启协程专门负责光标 (█) 的 180ms 周期性呼吸闪烁，与打印内容实时拼合
        cursorJob = lifecycleScope.launch {
            while (true) {
                cursorVisible = !cursorVisible
                val currentText = fullText.toString()
                binding.tvTerminalLog.text = if (cursorVisible) "$currentText █" else "$currentText  "
                delay(180)
            }
        }

        // 高速打字机式打字，每一行逐字符打印，并带有行延迟以仿真诊断速度
        for (i in logs.indices) {
            val line = logs[i]
            for (char in line) {
                fullText.append(char)
                binding.tvTerminalLog.text = "$fullText █"
                delay(12) // 逐字符高频输出
            }
            fullText.append("\n")
            delay(150) // 诊断诊断间隔停顿
        }

        // 自检流程完毕，撤销光标协程并清除最后的临时光标，保持干净呈现
        cursorJob?.cancel()
        binding.tvTerminalLog.text = fullText.toString()

        // 视觉定格 350 毫秒，以便用户尽情饱览自检成果
        delay(350)

        // 4. 热过渡咬合跳转至主控制台
        val intent = Intent(this, MainActivity::class.java)
        startActivity(intent)
        // 采用淡入淡出的热无缝跳转转场
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
        finish()
    }

    override fun onDestroy() {
        cursorJob?.cancel()
        super.onDestroy()
    }
}
