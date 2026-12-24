package app.anre.data

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import app.anre.BuildConfig
import app.anre.core.AppRelease
import app.anre.core.DriveFolder
import app.anre.core.Releases
import app.anre.core.TextDecoder
import app.anre.work.UpdateReceiver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Папка не открыта по ссылке либо в ней лежит не наша программа. */
class UpdateRejected(val closed: Boolean) : IOException(if (closed) "folder is closed" else "foreign package")

/** Новые версии приложения со страницы проекта в GitHub или из папки Google Диска. Обращается только туда и только по просьбе читателя. */
class Updater(private val context: Context, private val http: Http) {
    private val dir get() = File(context.cacheDir, "update").apply { mkdirs() }

    /** null — установлена последняя версия. Пустой [link] — страница проекта. С [beta] годятся и пробные версии; в папке на Диске они не различаются. */
    suspend fun check(link: String, beta: Boolean): AppRelease? {
        if (link.isBlank()) return latest(beta)
        val id = DriveFolder.id(link) ?: throw BadAddress()
        val page = File(dir, "list.html")
        try {
            val d = try { http.get(DriveFolder.listUrl(id), page, 4L * 1024 * 1024) } catch (e: HttpError) { if (e.code in 400..404) throw UpdateRejected(true) else throw e }
            // Закрытая папка отправляет на страницу входа.
            if ("accounts.google.com" in d.url) throw UpdateRejected(true)
            return withContext(Dispatchers.Default) { DriveFolder.newest(DriveFolder.list(TextDecoder.decode(page.readBytes())).files, BuildConfig.VERSION_CODE) }
        } finally { page.delete() }
    }

    private suspend fun latest(beta: Boolean): AppRelease? {
        val page = File(dir, "latest.json")
        try {
            // Закрытый проект для посторонних выглядит несуществующим.
            try { http.get(if (beta) Releases.ALL else Releases.LATEST, page, 4L * 1024 * 1024) } catch (e: HttpError) { throw if (e.code == 404) UpdateRejected(true) else e }
            return try { page.readText().let { if (beta) Releases.newestOf(it, BuildConfig.VERSION_CODE) else Releases.newest(it, BuildConfig.VERSION_CODE) } } catch (e: IllegalArgumentException) { throw IOException("bad answer", e) }
        } finally { page.delete() }
    }

    suspend fun download(f: AppRelease): File = withContext(Dispatchers.IO) {
        val apk = File(dir, "${f.build}.apk")
        if (!apk.exists()) {
            dir.listFiles()?.forEach { it.delete() }
            val part = File(dir, "part")
            http.get(f.url, part, 300L * 1024 * 1024)
            if (!part.renameTo(apk)) throw IOException("rename")
        }
        if (!trusted(apk)) { apk.delete(); throw UpdateRejected(false) }
        apk
    }

    /** Ставим только более новую версию этого же приложения с тем же ключом подписи. */
    private fun trusted(apk: File): Boolean {
        val pm = context.packageManager
        @Suppress("DEPRECATION") // До Android 9 другого способа узнать подпись нет.
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val theirs = pm.getPackageArchiveInfo(apk.path, flags) ?: return false
        val ours = pm.getPackageInfo(context.packageName, flags)
        return theirs.packageName == ours.packageName && PackageInfoCompat.getLongVersionCode(theirs) > PackageInfoCompat.getLongVersionCode(ours) &&
            signers(ours).let { it.isNotEmpty() && it == signers(theirs) }
    }

    @Suppress("DEPRECATION")
    private fun signers(p: PackageInfo): Set<String> =
        (if (Build.VERSION.SDK_INT >= 28) p.signingInfo?.apkContentsSigners else p.signatures).orEmpty().map { it.toCharsString() }.toSet()

    /** Разрешил ли читатель установку из этого приложения. */
    fun allowed() = context.packageManager.canRequestPackageInstalls()

    suspend fun install(apk: File) = withContext(Dispatchers.IO) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            // Начиная с Android 12 обновление самого себя может пройти без вопросов.
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { s ->
                s.openWrite("app", 0, apk.length()).use { out -> apk.inputStream().use { it.copyTo(out) }; s.fsync(out) }
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                s.commit(PendingIntent.getBroadcast(context, id, Intent(context, UpdateReceiver::class.java), flags).intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw e as? IOException ?: IOException(e)
        }
    }

    companion object {
        val failure = MutableStateFlow<String?>(null)

        /** Проверка обновлений разрешена, даже когда остальная сеть выключена: её включают отдельно. */
        fun of(context: Context) = Updater(context.applicationContext, Http(context.applicationContext) { true })
    }
}
