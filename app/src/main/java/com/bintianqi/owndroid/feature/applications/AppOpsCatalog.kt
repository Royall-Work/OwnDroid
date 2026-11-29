package com.bintianqi.owndroid.feature.applications

import android.app.AppOpsManager
import android.content.Context
import android.os.Build.VERSION
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

data class AppOpEntry(
    val code: Int,
    val name: String,
    val label: String,
    val publicName: String,
    val permission: String?,
    val defaultMode: Int?,
    val currentMode: Int?,
    val switchCode: Int?,
    val switchName: String?,
    val uidMode: Boolean,
    val canReset: Boolean,
    val restrictsRead: Boolean,
    val readError: String?
)

data class AppOpModeInfo(
    val value: Int,
    val name: String,
    val label: String
)

object AppOpsCatalog {
    fun getOperations(context: Context, packageName: String): List<AppOpEntry> {
        val packageInfo = context.packageManager.getApplicationInfo(packageName, 0)
        val appOps = context.getSystemService(AppOpsManager::class.java)
            ?: throw IllegalStateException("AppOpsManager unavailable")
        val clazz = AppOpsManager::class.java
        val publicNameMethod = getStaticMethod(clazz, "opToPublicName", Int::class.javaPrimitiveType!!)
            ?: throw NoSuchMethodException("AppOpsManager.opToPublicName")
        val count = getOperationCount(clazz, publicNameMethod)
        val nameMethod = getStaticMethod(clazz, "opToName", Int::class.javaPrimitiveType!!)
        val permissionMethod = getStaticMethod(clazz, "opToPermission", Int::class.javaPrimitiveType!!)
        val defaultModeMethod = getStaticMethod(clazz, "opToDefaultMode", Int::class.javaPrimitiveType!!)
        val switchMethod = getStaticMethod(clazz, "opToSwitch", Int::class.javaPrimitiveType!!)
        val resetMethod = getStaticMethod(clazz, "opAllowsReset", Int::class.javaPrimitiveType!!)
        val restrictReadMethod = getStaticMethod(clazz, "opRestrictsRead", Int::class.javaPrimitiveType!!)
        val runtimePermissionMethod = getStaticMethod(clazz, "opIsRuntimePermission", Int::class.javaPrimitiveType!!)
        val uidPermissionMethod = getStaticMethod(clazz, "opIsUidAppOpPermission", Int::class.javaPrimitiveType!!)

        return buildList {
            for (code in 0 until count) {
                val publicName = try {
                    invoke(publicNameMethod, null, code) as? String
                } catch (_: Exception) {
                    null
                } ?: continue
                if (publicName.isBlank()) continue

                val name = invokeOptional(nameMethod, code)?.toString()
                    ?.takeIf { it.isNotBlank() && !it.startsWith("Unknown(") }
                    ?: publicName.substringAfter(':')
                val permission = invokeOptional(permissionMethod, code) as? String
                val defaultMode = (invokeOptional(defaultModeMethod, code) as? Number)?.toInt()
                val switchCode = (invokeOptional(switchMethod, code) as? Number)?.toInt()
                val switchName = switchCode?.let {
                    invokeOptional(nameMethod, it)?.toString()
                        ?.takeIf { value -> value.isNotBlank() && !value.startsWith("Unknown(") }
                }
                val modeCode = switchCode ?: code
                val uidMode = (invokeOptional(runtimePermissionMethod, modeCode) as? Boolean) == true ||
                    (invokeOptional(uidPermissionMethod, modeCode) as? Boolean) == true
                val readResult = try {
                    readRawMode(appOps, publicName, packageInfo.uid, packageName) to null
                } catch (e: Exception) {
                    null to describeError(e)
                }
                val currentMode = readResult.first
                val readError = readResult.second

                add(
                    AppOpEntry(
                        code = code,
                        name = name,
                        label = name.replace('_', ' ').lowercase()
                            .replaceFirstChar { it.titlecase() },
                        publicName = publicName,
                        permission = permission,
                        defaultMode = defaultMode,
                        currentMode = currentMode,
                        switchCode = switchCode,
                        switchName = switchName,
                        uidMode = uidMode,
                        canReset = (invokeOptional(resetMethod, code) as? Boolean) ?: true,
                        restrictsRead = (invokeOptional(restrictReadMethod, code) as? Boolean) ?: false,
                        readError = readError
                    )
                )
            }
        }.sortedBy { it.label.lowercase() }
    }

    fun getModes(): List<AppOpModeInfo> {
        val names = try {
            val field = AppOpsManager::class.java.getDeclaredField("MODE_NAMES").apply {
                isAccessible = true
            }
            field.get(null) as? Array<*>
        } catch (_: Exception) {
            null
        }
        if (names != null) {
            return names.mapIndexedNotNull { index, value ->
                val name = value as? String ?: return@mapIndexedNotNull null
                AppOpModeInfo(index, name, modeLabel(name))
            }
        }
        val modes = mutableListOf(
            AppOpModeInfo(AppOpsManager.MODE_ALLOWED, "allow", "Allow"),
            AppOpModeInfo(AppOpsManager.MODE_IGNORED, "ignore", "Deny (Ignore)"),
            AppOpModeInfo(AppOpsManager.MODE_ERRORED, "deny", "Deny (Error)"),
            AppOpModeInfo(AppOpsManager.MODE_DEFAULT, "default", "Default")
        )
        if (VERSION.SDK_INT >= 29) {
            modes += AppOpModeInfo(
                AppOpsManager.MODE_FOREGROUND, "foreground", "Foreground"
            )
        }
        return modes.distinctBy { it.value }
    }

    fun setMode(context: Context, packageName: String, operation: AppOpEntry, mode: Int) {
        val uid = context.packageManager.getApplicationInfo(packageName, 0).uid
        val appOps = context.getSystemService(AppOpsManager::class.java)
            ?: throw IllegalStateException("AppOpsManager unavailable")
        val clazz = AppOpsManager::class.java
        if (operation.uidMode) {
            val stringMethod = getMethod(
                clazz, "setUidMode", String::class.java, Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!
            )
            if (stringMethod != null) {
                invoke(stringMethod, appOps, operation.publicName, uid, mode)
                return
            }
            val codeMethod = getMethod(
                clazz, "setUidMode", Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!
            ) ?: throw NoSuchMethodException("AppOpsManager.setUidMode")
            invoke(codeMethod, appOps, operation.code, uid, mode)
            return
        }
        val stringMethod = getMethod(
            clazz, "setMode", String::class.java, Int::class.javaPrimitiveType!!,
            String::class.java, Int::class.javaPrimitiveType!!
        )
        if (stringMethod != null) {
            invoke(stringMethod, appOps, operation.publicName, uid, packageName, mode)
            return
        }
        val codeMethod = getMethod(
            clazz, "setMode", Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!,
            String::class.java, Int::class.javaPrimitiveType!!
        ) ?: throw NoSuchMethodException("AppOpsManager.setMode")
        invoke(codeMethod, appOps, operation.code, uid, packageName, mode)
    }

    fun describeError(error: Throwable): String {
        val cause = rootCause(error)
        return "${cause.javaClass.simpleName}: ${cause.localizedMessage ?: "Unknown error"}"
    }

    private fun readRawMode(
        appOps: AppOpsManager, opName: String, uid: Int, packageName: String
    ): Int {
        val clazz = AppOpsManager::class.java
        val currentApiMethod = getMethod(
            clazz, "checkOpRawNoThrow", String::class.java, Int::class.javaPrimitiveType!!,
            String::class.java, String::class.java
        )
        if (currentApiMethod != null) {
            try {
                return (invoke(currentApiMethod, appOps, opName, uid, packageName, null) as Number).toInt()
            } catch (e: Exception) {
                val legacyMethod = getMethod(
                    clazz, "unsafeCheckOpRawNoThrow", String::class.java,
                    Int::class.javaPrimitiveType!!, String::class.java
                )
                if (legacyMethod == null) throw e
                try {
                    return (invoke(legacyMethod, appOps, opName, uid, packageName) as Number).toInt()
                } catch (_: Exception) {
                    throw e
                }
            }
        }
        val legacyMethod = getMethod(
            clazz, "unsafeCheckOpRawNoThrow", String::class.java,
            Int::class.javaPrimitiveType!!, String::class.java
        )
        if (legacyMethod != null) {
            return (invoke(legacyMethod, appOps, opName, uid, packageName) as Number).toInt()
        }
        val fallbackMethod = getMethod(
            clazz, "checkOpNoThrow", String::class.java,
            Int::class.javaPrimitiveType!!, String::class.java
        ) ?: throw NoSuchMethodException("AppOpsManager raw mode query")
        return (invoke(fallbackMethod, appOps, opName, uid, packageName) as Number).toInt()
    }

    private fun getOperationCount(clazz: Class<*>, publicNameMethod: Method): Int {
        for (fieldName in arrayOf("_NUM_OP", "NUM_OP")) {
            try {
                val field = clazz.getDeclaredField(fieldName).apply { isAccessible = true }
                val count = field.getInt(null)
                if (count > 0 && count <= 4096) return count
            } catch (_: Exception) {}
        }
        try {
            val field = clazz.getDeclaredField("sAppOpInfos").apply { isAccessible = true }
            val count = (field.get(null) as? Array<*>)?.size ?: 0
            if (count > 0 && count <= 4096) return count
        } catch (_: Exception) {}
        var count = 0
        while (count < 4096) {
            try {
                invoke(publicNameMethod, null, count)
                count++
            } catch (_: Exception) {
                break
            }
        }
        if (count == 0) throw IllegalStateException("Unable to enumerate Android AppOps")
        return count
    }

    private fun getStaticMethod(clazz: Class<*>, name: String, vararg types: Class<*>): Method? =
        getMethod(clazz, name, *types)

    private fun getMethod(clazz: Class<*>, name: String, vararg types: Class<*>): Method? {
        return try {
            clazz.getDeclaredMethod(name, *types).apply { isAccessible = true }
        } catch (_: NoSuchMethodException) {
            null
        }
    }

    private fun invokeOptional(method: Method?, code: Int): Any? {
        return if (method == null) null else try {
            invoke(method, null, code)
        } catch (_: Exception) {
            null
        }
    }

    private fun invoke(method: Method, receiver: Any?, vararg args: Any?): Any? {
        return try {
            method.invoke(receiver, *args)
        } catch (e: InvocationTargetException) {
            val cause = e.targetException
            if (cause is Exception) throw cause
            throw RuntimeException(cause)
        }
    }

    private fun rootCause(error: Throwable): Throwable {
        var cause = error
        while (cause is InvocationTargetException && cause.targetException != null) {
            cause = cause.targetException
        }
        return cause
    }

    private fun modeLabel(name: String): String {
        return when (name.lowercase()) {
            "allow" -> "Allow"
            "ignore" -> "Deny (Ignore)"
            "deny" -> "Deny (Error)"
            "default" -> "Default"
            "foreground" -> "Foreground"
            else -> name.replace('_', ' ').lowercase().replaceFirstChar { it.titlecase() }
        }
    }
}
