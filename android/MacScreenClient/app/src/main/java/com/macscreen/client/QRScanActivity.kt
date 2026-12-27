package com.macscreen.client

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * 扫码配对：CameraX 预览 + ML Kit 条码识别。
 * 识别到 macscreen:// 协议二维码后 setResult("content") 并结束。
 * 继承 BaseActivity（语言/深色跟随，T66 起为 AppCompatActivity——自身即 LifecycleOwner，
 * 生命周期自动分发，CameraX 直接 bindToLifecycle(this)，不再手动桥接）。
 */
class QRScanActivity : BaseActivity() {

    private val executor = Executors.newSingleThreadExecutor()
    private val mainExecutor = Executor { r -> Handler(Looper.getMainLooper()).post(r) }
    private var done = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), 201)
            return
        }
        startCamera()
    }

    override fun onDestroy() {
        super.onDestroy()
        executor.shutdown()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 201) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                startCamera()
            } else {
                Toast.makeText(this, getString(R.string.qr_camera_permission), Toast.LENGTH_LONG).show()
                finish()
            }
        }
    }

    private fun startCamera() {
        val dp = resources.displayMetrics.density
        val previewView = PreviewView(this)
        val hint = TextView(this).apply {
            text = getString(R.string.qr_hint)
            // 相机预览上的内容层：白字 + 半透明黑衬底（T62：亮色画面下裸白字不可读），不随主题变色
            setTextColor(-1)
            textSize = 16f
            setBackgroundResource(R.drawable.bg_scrim)
            setPadding((12 * dp).toInt(), (8 * dp).toInt(), (12 * dp).toInt(), (8 * dp).toInt())
        }
        // T66：右上角关闭按钮（48dp 触控目标，白 X + 半透明黑衬底——相机内容层恒定样式）
        val closeBtn = android.widget.ImageButton(this).apply {
            setImageResource(R.drawable.ic_close)
            setImageTintList(android.content.res.ColorStateList.valueOf(-1))
            contentDescription = getString(R.string.cd_close)
            setBackgroundResource(R.drawable.bg_scrim)
            setOnClickListener { finish() }
        }
        val frame = FrameLayout(this)
        frame.addView(previewView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        frame.addView(hint, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            setMargins(0, 0, 0, (80 * dp).toInt())
        })
        frame.addView(closeBtn, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END))
        // edge-to-edge：预览满屏，关闭按钮用内边距避开状态栏/刘海（T66）
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(closeBtn) { v, insets ->
            val bars = insets.getInsets(
                androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            v.setPadding((12 * dp).toInt(), (12 * dp).toInt() + bars.top,
                (12 * dp).toInt(), (12 * dp).toInt())
            insets
        }
        setContentView(frame)

        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            try {
                val provider = providerFuture.get()
                val preview = Preview.Builder().build()
                preview.setSurfaceProvider(previewView.surfaceProvider)

                val options = BarcodeScannerOptions.Builder()
                    .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
                    .build()
                val scanner = BarcodeScanning.getClient(options)
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(executor) { proxy -> analyze(proxy, scanner) }

                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            } catch (e: Exception) {
                Toast.makeText(this, getString(R.string.qr_camera_fail_fmt, e.message), Toast.LENGTH_LONG).show()
                finish()
            }
        }, mainExecutor)
    }

    @OptIn(ExperimentalGetImage::class)
    private fun analyze(proxy: ImageProxy, scanner: BarcodeScanner) {
        val mediaImage = proxy.image
        if (mediaImage == null || done) {
            proxy.close()
            return
        }
        val image = InputImage.fromMediaImage(mediaImage, proxy.imageInfo.rotationDegrees)
        scanner.process(image)
            .addOnSuccessListener { barcodes ->
                for (bc in barcodes) {
                    val content = bc.rawValue ?: continue
                    if (content.startsWith("macscreen://")) {
                        done = true
                        setResult(RESULT_OK, Intent().putExtra("content", content))
                        finish()
                        return@addOnSuccessListener
                    }
                }
            }
            .addOnCompleteListener { proxy.close() }
    }
}
