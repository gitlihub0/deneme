package com.webtoon.ceviri

import android.app.Activity
import android.app.AlertDialog
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Güncelleme denetimi ve indirme pencereleri; hem ana ekrandan hem ayarlardan kullanılır. */
class UpdateHelper(private val activity: Activity, private val scope: CoroutineScope) {
    private val updater = Updater(activity.applicationContext)

    fun cleanup() = updater.cleanup()

    /** GitHub'da yeni sürüm var mı diye bakar; varsa onay penceresi açar. */
    fun check(manual: Boolean) {
        scope.launch {
            try {
                val r = updater.check()
                if (r == null) {
                    if (manual) toast("Uygulama güncel (v${BuildConfig.VERSION_NAME})", short = true)
                } else {
                    showDialog(r)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (manual) toast("Güncelleme denetlenemedi: ${e.message}")
            }
        }
    }

    private fun showDialog(r: ReleaseInfo) {
        if (activity.isFinishing) return
        val mb = if (r.size > 0) " (%.1f MB)".format(r.size / 1048576.0) else ""
        val notes = if (r.notes.isBlank()) "" else "\n\n" + r.notes.take(600)
        AlertDialog.Builder(activity)
            .setTitle("Yeni sürüm: ${r.tag}")
            .setMessage("Şu an: v${BuildConfig.VERSION_NAME}$mb$notes")
            .setPositiveButton("Güncelle") { _, _ -> downloadAndInstall(r) }
            .setNegativeButton("Sonra", null)
            .show()
    }

    private fun downloadAndInstall(r: ReleaseInfo) {
        val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        val box = LinearLayout(activity).apply {
            setPadding(48, 32, 48, 8)
            addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        var job: Job? = null
        val dlg = AlertDialog.Builder(activity)
            .setTitle("${r.tag} indiriliyor…")
            .setView(box)
            .setCancelable(false)
            .setNegativeButton("İptal") { _, _ -> job?.cancel() }
            .show()
        job = scope.launch {
            try {
                val apk = updater.download(r) { p -> activity.runOnUiThread { bar.progress = p } }
                dlg.dismiss()
                if (!updater.install(activity, apk)) {
                    toast("Bu uygulama için \"bilinmeyen kaynaklardan yüklemeye\" izin ver, sonra tekrar Güncelle'ye bas.")
                }
            } catch (e: CancellationException) {
                dlg.dismiss()
            } catch (e: Throwable) {
                dlg.dismiss()
                toast("Güncelleme başarısız: ${e.message}")
            }
        }
    }

    private fun toast(msg: String, short: Boolean = false) {
        Toast.makeText(activity, msg, if (short) Toast.LENGTH_SHORT else Toast.LENGTH_LONG).show()
    }
}
