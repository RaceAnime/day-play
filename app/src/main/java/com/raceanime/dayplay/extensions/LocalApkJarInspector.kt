package com.raceanime.dayplay.extensions

import android.content.Context
import android.content.pm.PackageManager
import com.raceanime.dayplay.core.repo.CompatibilityStatus
import com.raceanime.dayplay.core.repo.ExtensionFormat
import com.raceanime.dayplay.core.repo.InstalledExtension
import java.io.File
import java.util.zip.ZipFile

/**
 * Inspects locally imported `.apk` / `.jar` music extensions for metadata, trust warnings,
 * and honest API compatibility badges (Echo `.eapk`, unknown DEX plugins, or unsupported host APIs).
 */
object LocalApkJarInspector {

    data class InspectionReport(
        val extension: InstalledExtension,
        val trustWarning: String,
    )

    fun inspect(context: Context, file: File): InspectionReport {
        val ext = file.extension.lowercase()
        val now = System.currentTimeMillis()
        val trustMsg = "Third-party compiled code (${file.name}). Only install extensions from authors you trust."

        if (ext == "jar") {
            val classes = runCatching {
                ZipFile(file).use { z -> z.entries().toList().map { it.name } }
            }.getOrDefault(emptyList())
            val isEchoCommon = classes.any { it.contains("dev/brahmkshatriya/echo/common") }
            val status = if (isEchoCommon) CompatibilityStatus.PARTIAL else CompatibilityStatus.INCOMPATIBLE_API
            val note = if (isEchoCommon) {
                "JAR references legacy Echo common APIs; Android prefers DEX (.eapk/.apk)."
            } else {
                "Unknown JVM JAR extension API — inspected locally, cannot auto-execute arbitrary JARs."
            }
            return InspectionReport(
                extension = InstalledExtension(
                    id = "jar_${file.nameWithoutExtension}",
                    packageId = file.nameWithoutExtension,
                    name = file.nameWithoutExtension,
                    version = "1.0.0",
                    format = ExtensionFormat.JAR_APK,
                    filePath = file.absolutePath,
                    description = "Imported local JAR",
                    installedAtMs = now,
                    compatibility = status,
                    compatibilityNote = note,
                ),
                trustWarning = trustMsg,
            )
        }

        // APK / EAPK archive inspection via PackageManager
        @Suppress("DEPRECATION")
        val flags = PackageManager.GET_META_DATA or PackageManager.GET_CONFIGURATIONS
        val info = context.packageManager.getPackageArchiveInfo(file.absolutePath, flags)
        val meta = info?.applicationInfo?.metaData
        val pkgName = info?.packageName ?: file.nameWithoutExtension
        val appName = meta?.getString("name") ?: info?.applicationInfo?.name ?: file.nameWithoutExtension
        val version = meta?.getString("version") ?: info?.versionName ?: "1.0.0"
        val isEchoLegacy = meta?.getString("class") != null && info?.reqFeatures.orEmpty().any {
            it.name?.startsWith("dev.brahmkshatriya.echo", true) == true
        }

        val format = if (isEchoLegacy || ext == "eapk") ExtensionFormat.EAPK else ExtensionFormat.JAR_APK
        val compat = if (isEchoLegacy) CompatibilityStatus.COMPATIBLE else CompatibilityStatus.INCOMPATIBLE_API
        val note = if (isEchoLegacy) {
            "Detected Echo legacy .eapk extension (compatible via DexClassLoader)."
        } else {
            "APK does not declare Echo legacy metadata (missing `class` meta-data / `dev.brahmkshatriya.echo.*` feature). Flagged honestly as incompatible."
        }

        return InspectionReport(
            extension = InstalledExtension(
                id = meta?.getString("id") ?: pkgName,
                packageId = pkgName,
                name = appName,
                version = version,
                format = format,
                filePath = file.absolutePath,
                description = meta?.getString("description").orEmpty(),
                author = meta?.getString("author").orEmpty(),
                installedAtMs = now,
                compatibility = compat,
                compatibilityNote = note,
            ),
            trustWarning = trustMsg,
        )
    }
}
