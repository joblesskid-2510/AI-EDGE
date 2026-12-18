package com.example.ai

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import java.util.Locale

data class DeviceHardwareProfile(
    val totalRamBytes: Long,
    val availableRamBytes: Long,
    val isLowRamDevice: Boolean,
    val freeStorageBytes: Long,
    val is64Bit: Boolean,
    val isPowerSaveMode: Boolean,
    val thermalStatus: Int,
    val socModel: String
)

data class ModelRecommendation(
    val recommended: LocalModelSpec,
    val eligible: List<LocalModelSpec>,
    val reason: String,
    val hasEnoughStorage: Boolean,
    val requiredFreeBytes: Long,
    val lowMemoryWarning: String?
)

object DeviceCapabilityProfiler {

    private const val MIN_EXTRA_STORAGE_BYTES = 300L * 1024L * 1024L

    fun inspect(context: Context): DeviceHardwareProfile {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        activityManager?.getMemoryInfo(memInfo)

        val statFs = runCatching { StatFs(context.filesDir.path) }.getOrNull()
        val freeStorage = statFs?.availableBytes ?: 0L

        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val powerSave = powerManager?.isPowerSaveMode ?: false
        val thermalStatus = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { powerManager?.currentThermalStatus ?: 0 }.getOrDefault(0)
        } else {
            0
        }

        val socModel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Build.SOC_MODEL.takeIf { it.isNotBlank() && it != Build.UNKNOWN } ?: Build.HARDWARE
        } else {
            Build.HARDWARE
        }

        return DeviceHardwareProfile(
            totalRamBytes = memInfo.totalMem,
            availableRamBytes = memInfo.availMem,
            isLowRamDevice = activityManager?.isLowRamDevice ?: false,
            freeStorageBytes = freeStorage,
            is64Bit = Build.SUPPORTED_64_BIT_ABIS.isNotEmpty(),
            isPowerSaveMode = powerSave,
            thermalStatus = thermalStatus,
            socModel = socModel
        )
    }

    fun recommend(
        profile: DeviceHardwareProfile,
        catalog: List<LocalModelSpec> = ModelCatalog.specs
    ): ModelRecommendation {
        require(catalog.isNotEmpty()) { "Model catalog must not be empty." }

        val sorted = catalog.sortedBy { it.minRamGb }
        val totalRamGb = profile.totalRamBytes / (1024.0 * 1024.0 * 1024.0)

        // Android reports totalMem slightly below marketing RAM (e.g. ~7.3–7.8 GB for an 8 GB phone).
        val maxTierRamGb = when {
            profile.isLowRamDevice -> 4
            totalRamGb >= 10.5 -> 12
            totalRamGb >= 6.8 -> 8
            totalRamGb >= 5.0 -> 6
            else -> 4
        }

        val ramEligible = sorted.filter { it.minRamGb <= maxTierRamGb }
            .ifEmpty { listOf(sorted.first()) }

        val storageFitting = ramEligible.filter { spec ->
            profile.freeStorageBytes >= requiredFreeBytesFor(spec)
        }

        val recommended = storageFitting.lastOrNull() ?: ramEligible.first()
        val requiredBytes = requiredFreeBytesFor(recommended)
        val hasEnoughStorage = profile.freeStorageBytes >= requiredBytes

        val lowMemoryWarning = when {
            !profile.is64Bit ->
                "This device uses a 32-bit CPU architecture, which is not supported for large on-device language models."
            totalRamGb in 0.1..3.0 ->
                String.format(
                    Locale.US,
                    "This device has %.1f GB of RAM. Closing background apps is recommended before running the assistant.",
                    totalRamGb
                )
            else -> null
        }

        val ramLabel = String.format(Locale.US, "%.0f GB", totalRamGb.coerceAtLeast(1.0))
        val reason = when {
            !hasEnoughStorage ->
                "Needs ${ModelCatalog.formatSize(requiredBytes)} of free space to install ${recommended.tier.displayName}."
            profile.isLowRamDevice ->
                "Selected Compact for smooth performance on low-memory devices."
            storageFitting.size < ramEligible.size ->
                "Selected ${recommended.tier.displayName} to fit available storage while keeping $ramLabel RAM responsive."
            else ->
                "Best balance of intelligence and speed for your device ($ramLabel RAM)."
        }

        return ModelRecommendation(
            recommended = recommended,
            eligible = ramEligible,
            reason = reason,
            hasEnoughStorage = hasEnoughStorage,
            requiredFreeBytes = requiredBytes,
            lowMemoryWarning = lowMemoryWarning
        )
    }

    fun requiredFreeBytesFor(spec: LocalModelSpec): Long {
        val ratioBound = (spec.sizeBytes * 1.25).toLong()
        val fixedBufferBound = spec.sizeBytes + MIN_EXTRA_STORAGE_BYTES
        return maxOf(ratioBound, fixedBufferBound)
    }

    fun shouldPreferCpuForThermals(profile: DeviceHardwareProfile): Boolean {
        // PowerManager.THERMAL_STATUS_SEVERE = 3
        return profile.isPowerSaveMode || profile.thermalStatus >= 3
    }
}
