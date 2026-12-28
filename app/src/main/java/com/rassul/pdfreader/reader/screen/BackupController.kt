package com.rassul.pdfreader.reader.screen

import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import com.rassul.pdfreader.reader.ReaderActivity
import com.rassul.pdfreader.ui.Icon
import com.rassul.pdfreader.ui.SheetItem
import com.rassul.pdfreader.ui.Ui
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * «Резервные копии» (FR-50, S): список копий этого документа из filesDir/backups (привязка по
 * хэшу адреса в имени файла), «Восстановить» с подтверждением и «Сохранить как копию…».
 */
internal class BackupController(private val a: ReaderActivity) {
    companion object { const val REQ_SAVE_BACKUP = 4301 }

    private var pendingSave: File? = null
    private val fmt = SimpleDateFormat("d MMMM yyyy, HH:mm", Locale("ru"))

    private fun list(uri: Uri): List<File> {
        val tag = "-${SaveController.uriTag(uri)}-"
        return SaveController.backupDir(a).listFiles()?.filter { it.isFile && it.name.contains(tag) }
            ?.sortedByDescending { it.lastModified() } ?: emptyList()
    }

    private fun sizeText(n: Long): String = when {
        n >= FileIo.MB -> "%.1f МБ".format(n / FileIo.MB.toDouble())
        else -> "${(n + 1023) / 1024} КБ"
    }

    fun show() {
        val d = a.doc ?: return
        val files = list(d.uri)
        if (files.isEmpty()) { Ui.toast(a, "Резервных копий этого файла нет"); return }
        var dlg: Dialog? = null
        dlg = Ui.showListSheet(a, "Резервные копии", files.map { f ->
            SheetItem(fmt.format(Date(f.lastModified())), icon = Icon.COPY, secondary = sizeText(f.length())) { dlg?.dismiss(); actions(f) }
        })
    }

    private fun actions(f: File) {
        var dlg: Dialog? = null
        val title = fmt.format(Date(f.lastModified()))
        dlg = Ui.showListSheet(a, title, listOf(
            SheetItem("Восстановить", icon = Icon.UNDO) { dlg?.dismiss(); confirmRestore(f, title) },
            SheetItem("Сохранить как копию…", icon = Icon.SAVE) { dlg?.dismiss(); saveAs(f) },
        ))
    }

    private fun confirmRestore(f: File, title: String) {
        val d = a.doc ?: return
        if (!a.canWrite) { Ui.toast(a, "Файл открыт только для чтения — используйте «Сохранить как копию…»"); return }
        if (a.saver.busy) { Ui.toast(a, "Идёт сохранение…"); return }
        Ui.showChoice(a, "Восстановить версию?", "Вернуть файл к версии от $title? Текущее содержимое файла будет заменено.", listOf(
            "Отмена" to {},
            "Восстановить" to {
                a.showBusy("Восстанавливаем…")
                a.bg.runIo {
                    try {
                        // текущая версия сама попадает в резервные копии
                        val dir = SaveController.backupDir(a).apply { mkdirs() }
                        val cur = File(dir, "${System.currentTimeMillis()}-${SaveController.uriTag(d.uri)}-${f.name.substringAfter('-').substringAfter('-')}")
                        FileIo.copyUriToFile(a.applicationContext, d.uri, cur)
                        FileIo.writeFileToUri(a.applicationContext, f, d.uri)
                        dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(5)?.forEach { if (it != f) it.delete() }
                        a.drafts.delete(d.uri.toString())
                        a.bg.ui {
                            a.hideBusy()
                            a.discardSessionAndReopen()
                            Ui.toast(a, "Файл восстановлен")
                        }
                    } catch (e: Throwable) {
                        a.bg.ui { a.hideBusy(); Ui.showChoice(a, "Не удалось восстановить", "Файл не изменён или изменён частично — копия текущей версии сохранена в резервных копиях.", listOf("OK" to {})) }
                    }
                }
            },
        ))
    }

    private fun saveAs(f: File) {
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/pdf")
            .putExtra(Intent.EXTRA_TITLE, f.name.substringAfter('-').substringAfter('-'))
        pendingSave = f
        try { a.startSystemUiForResult(i, REQ_SAVE_BACKUP) }
        catch (_: ActivityNotFoundException) { pendingSave = null; Ui.toast(a, "Не найдено приложение для выбора места сохранения") }
    }

    fun onSaveTarget(target: Uri?) {
        val f = pendingSave ?: return
        pendingSave = null
        if (target == null) return
        a.bg.runIo {
            val ok = try { FileIo.writeFileToUri(a.applicationContext, f, target); true } catch (_: Throwable) { false }
            a.bg.ui { Ui.toast(a, if (ok) "Копия сохранена" else "Не удалось сохранить копию") }
        }
    }
}
