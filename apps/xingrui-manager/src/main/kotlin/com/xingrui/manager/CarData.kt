package com.xingrui.manager

import android.content.Context
import android.os.Handler
import android.os.Looper
import dalvik.system.DexClassLoader
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Modifier
import java.util.Locale

/** A stopped worker can never become active again when the next page starts a new worker. */
internal class PollingSessionGate {
    @Volatile private var generation = 0L
    @Volatile private var running = false
    @Synchronized fun begin(): Long { generation++; running = true; return generation }
    @Synchronized fun stop() { generation++; running = false }
    fun active(token: Long): Boolean = running && token == generation
    fun isRunning(): Boolean = running
    @Synchronized fun finish(token: Long) { if (token == generation) running = false }
}

/** Parse values only. Property IDs, area IDs, timestamps and error codes are never a fallback value. */
internal object CarValueParser {
    private const val NUMBER = "[-+]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][-+]?\\d+)?"
    private val scalar = Regex("^$NUMBER$")
    private val value = Regex("(?i)(?<![A-Za-z])(?:mValue|value|floatValue|intValue)[\"']?\\s*[=:]\\s*\\[?\\s*($NUMBER)(?![\\d.eE])")
    private val status = Regex("(?i)(?:mStatus|status)[\"']?\\s*[=:]\\s*[\"']?([A-Za-z_]+|[-+]?\\d+)")
    fun parse(text: String): Float {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return Float.NaN
        val lower = trimmed.lowercase(Locale.ROOT)
        if (listOf("can't find service", "unknown command", "usage", "error", "exception", "denied", "unavailable", "not available", "[exit", "超时", "已拒绝").any { it in lower }) return Float.NaN
        for (match in status.findAll(trimmed)) if (match.groupValues[1].uppercase(Locale.ROOT) !in setOf("0", "AVAILABLE", "STATUS_AVAILABLE")) return Float.NaN
        val token = if (scalar.matches(trimmed)) trimmed else value.find(trimmed)?.groupValues?.get(1) ?: return Float.NaN
        return token.toFloatOrNull()?.takeIf { it.isFinite() } ?: Float.NaN
    }
}

internal object CarReadingConversions {
    fun nonnegative(value: Float): Float = if (value.isFinite() && value >= 0f) value else Float.NaN
    /** Both standard speed properties are meters/second, including the display speed property. */
    fun speed(displayMps: Float, mps: Float): Float {
        val raw = if (displayMps.isFinite()) displayMps else mps
        return (kotlin.math.abs(raw) * 3.6f).takeIf { it.isFinite() && it in 0f..320f } ?: Float.NaN
    }
    fun tireBar(kilopascals: Float): Float = nonnegative(kilopascals) / 100f
    fun rangeKm(meters: Float): Float = nonnegative(meters) / 1000f
    fun fuelPercent(milliliters: Float, capacityMilliliters: Float): Float =
        if (milliliters.isFinite() && capacityMilliliters.isFinite() && capacityMilliliters > 0f &&
            milliliters >= 0f && milliliters <= capacityMilliliters)
            (milliliters.toDouble() / capacityMilliliters * 100.0).toFloat() else Float.NaN
}

/**
 * Read-only adapters for properties present in the captured vehicle property catalogue.
 * Standard AAOS contracts: both speed properties m/s -> km/h, odometer km,
 * FUEL_LEVEL / INFO_FUEL_CAPACITY ml -> %, range m -> km, tyre kPa -> bar.
 * The vendor's conformance has not been verified on a connected unit in this migration.
 * No magnitude heuristic or assumed fuel capacity is used; missing inputs stay NaN.
 */
object CarData {
    const val CAR_JAR = "/system/framework/android.car.jar"
    const val PROP_SPEED = 291504647
    const val PROP_SPEED_DISPLAY = 291504648
    const val PROP_ODOMETER = 291504644
    const val PROP_FUEL = 291504903
    const val PROP_FUEL_CAPACITY = 291504388
    const val PROP_RANGE = 291504904
    const val PROP_TIRE = 392168201
    const val AREA_FL = 1
    const val AREA_FR = 2
    const val AREA_RL = 4
    const val AREA_RR = 8

    class Snapshot {
        @JvmField var speed = Float.NaN
        @JvmField var odometer = Float.NaN
        @JvmField var fuel = Float.NaN
        @JvmField var range = Float.NaN
        @JvmField val tires = FloatArray(4) { Float.NaN }
        @JvmField var source = ""
        @JvmField var error = ""
        @JvmField var stamp = 0L
        fun hasAny(): Boolean = speed.isFinite() || odometer.isFinite() || fuel.isFinite() || range.isFinite() || tires.any { it.isFinite() }
        fun tire(index: Int): Float = tires[index]
    }
    fun interface Listener { fun onSnapshot(snapshot: Snapshot) }
    private val lock = Any()
    private val gate = PollingSessionGate()
    @Volatile private var worker: Thread? = null
    @Volatile private var listener: Listener? = null
    @Volatile private var lastMode = ""

    @JvmStatic fun start(context: Context, listener: Listener) {
        synchronized(lock) {
            this.listener = listener
            if (gate.isRunning() && worker?.isAlive == true) return
            val token = gate.begin()
            val app = context.applicationContext ?: context
            worker = Thread({ loop(app, token) }, "xingrui-cardata-$token").apply { isDaemon = true; start() }
        }
    }

    @JvmStatic fun stop() {
        synchronized(lock) {
            gate.stop()
            listener = null
            lastMode = ""
            val previous = worker
            worker = null
            previous?.interrupt()
        }
    }
    @JvmStatic fun isRunning(): Boolean = gate.isRunning() && worker?.isAlive == true
    @JvmStatic fun mode(): String = lastMode

    private fun loop(context: Context, token: Long) {
        var api: CarApi? = null
        try {
            api = CarApi.open(context)
            var tick = 0
            while (gate.active(token) && !Thread.currentThread().isInterrupted) {
                var current = api ?: break
                if (tick > 0 && tick % 5 == 0 && !current.ready()) {
                    current.close()
                    current = CarApi.open(context)
                    api = current
                }
                val activeApi = current
                val snapshot = Snapshot().also { it.stamp = System.currentTimeMillis() }
                val shell = ShellApi()
                var fromCar = false
                var fromShell = false
                fun read(property: Int, area: Int = 0): Float {
                    if (!gate.active(token) || Thread.currentThread().isInterrupted) return Float.NaN
                    val direct = if (activeApi.ready()) activeApi.readFloat(property, area) else Float.NaN
                    if (direct.isFinite()) { fromCar = true; return direct }
                    val fallback = shell.get(property, area)
                    if (fallback.isFinite()) fromShell = true
                    return fallback
                }
                val display = read(PROP_SPEED_DISPLAY)
                val speed = if (display.isFinite()) Float.NaN else read(PROP_SPEED)
                snapshot.speed = CarReadingConversions.speed(display, speed)
                snapshot.odometer = CarReadingConversions.nonnegative(read(PROP_ODOMETER))
                snapshot.fuel = CarReadingConversions.fuelPercent(read(PROP_FUEL), read(PROP_FUEL_CAPACITY))
                snapshot.range = CarReadingConversions.rangeKm(read(PROP_RANGE))
                for ((index, area) in intArrayOf(AREA_FL, AREA_FR, AREA_RL, AREA_RR).withIndex())
                    snapshot.tires[index] = CarReadingConversions.tireBar(read(PROP_TIRE, area))
                snapshot.source = listOfNotNull(if (fromCar) "CarPropertyManager" else null,
                    if (fromShell) "cmd car_service" else null).joinToString(" + ")
                if (!snapshot.hasAny()) snapshot.error = listOf(activeApi.error(), shell.error()).filter { it.isNotBlank() }.distinct().joinToString("；")
                    .ifEmpty { "车辆属性未接入或当前不可用" }
                synchronized(lock) {
                    if (gate.active(token)) {
                        lastMode = snapshot.source
                        try { listener?.onSnapshot(snapshot) } catch (_: Exception) { }
                    }
                }
                tick++
                Thread.sleep(if (snapshot.hasAny()) 1000L else 5000L)
            }
        } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        catch (error: Exception) {
            synchronized(lock) {
                if (gate.active(token)) try {
                    listener?.onSnapshot(Snapshot().also { it.stamp = System.currentTimeMillis(); it.error = error.message.orEmpty() })
                } catch (_: Exception) { }
            }
        } finally {
            api?.close()
            synchronized(lock) {
                gate.finish(token)
                if (worker === Thread.currentThread()) { worker = null; listener = null; lastMode = "" }
            }
        }
    }

    internal class CarApi {
        private var car: Any? = null
        private var manager: Any? = null
        private var failure = ""

        companion object {
            fun open(context: Context): CarApi {
                val adapter = CarApi()
                try {
                    val type = try { Class.forName("android.car.Car") } catch (_: ClassNotFoundException) {
                        if (!File(CAR_JAR).isFile) { adapter.failure = "无 android.car 类库"; return adapter }
                        DexClassLoader(CAR_JAR, context.codeCacheDir.path, null, CarData::class.java.classLoader).loadClass("android.car.Car")
                    }
                    adapter.car = create(type, context)
                    val car = adapter.car ?: run { adapter.failure = "Car.createCar 不可用"; return adapter }
                    try {
                        val connected = type.getMethod("isConnected").invoke(car)
                        if (connected == false) {
                            try { type.getMethod("connect").invoke(car) } catch (_: NoSuchMethodException) { }
                            var attempts = 0
                            while (attempts++ < 40 && type.getMethod("isConnected").invoke(car) == false) Thread.sleep(100)
                            if (type.getMethod("isConnected").invoke(car) == false) {
                                adapter.failure = "CarService 连接超时，请检查服务绑定与权限"
                                adapter.close()
                                return adapter
                            }
                        }
                    } catch (_: NoSuchMethodException) { }
                    adapter.manager = try { type.getMethod("getCarManager", String::class.java).invoke(car, "property") }
                    catch (_: NoSuchMethodException) {
                        val propertyType = Class.forName("android.car.hardware.property.CarPropertyManager", false, type.classLoader)
                        type.getMethod("getCarManager", Class::class.java).invoke(car, propertyType)
                    }
                    if (adapter.manager == null) { adapter.failure = "车辆属性服务不可用"; adapter.close() }
                } catch (error: InterruptedException) { adapter.close(); throw error }
                catch (error: Throwable) { adapter.note(error); adapter.close() }
                return adapter
            }

            private fun create(type: Class<*>, context: Context): Any? {
                val handler = Handler(Looper.getMainLooper())
                // Android 9 calls this listener unconditionally from its connection callback.
                val connection = object : android.content.ServiceConnection {
                    override fun onServiceConnected(name: android.content.ComponentName, service: android.os.IBinder) { }
                    override fun onServiceDisconnected(name: android.content.ComponentName) { }
                }
                var failure: Throwable? = null
                for (method in type.methods.filter { it.name == "createCar" && Modifier.isStatic(it.modifiers) }.sortedBy { it.parameterCount }) {
                    val parameters = method.parameterTypes
                    val args: Array<Any?> = when {
                        parameters.size == 1 && parameters[0].isInstance(context) -> arrayOf(context)
                        parameters.size == 2 && parameters[0].isInstance(context) && parameters[1].isInstance(handler) -> arrayOf(context, handler)
                        parameters.size == 2 && parameters[0].isInstance(context) && parameters[1].name == "android.content.ServiceConnection" -> arrayOf(context, connection)
                        parameters.size == 3 && parameters[0].isInstance(context) && parameters[1].name == "android.content.ServiceConnection" && parameters[2].isInstance(handler) -> arrayOf(context, connection, handler)
                        else -> continue
                    }
                    try { method.invoke(null, *args)?.let { return it } }
                    catch (error: ReflectiveOperationException) { failure = error }
                }
                failure?.let { throw it }
                return null
            }
        }

        fun ready(): Boolean {
            if (manager == null || car == null) return false
            return try { car!!.javaClass.getMethod("isConnected").invoke(car) != false } catch (_: NoSuchMethodException) { true }
            catch (error: Exception) { note(error); false }
        }

        fun readFloat(property: Int, area: Int): Float {
            val target = manager ?: return Float.NaN
            // Prefer status-bearing CarPropertyValue; an unavailable value that happens to be 0 is still missing.
            try {
                val method = target.javaClass.getMethod("getProperty", Class::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                return unpack(method.invoke(target, java.lang.Float::class.java, property, area))
            } catch (_: NoSuchMethodException) { }
            catch (error: Exception) { note(error); return Float.NaN }
            try {
                val method = target.javaClass.getMethod("getProperty", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                return unpack(method.invoke(target, property, area))
            } catch (_: NoSuchMethodException) { }
            catch (error: Exception) { note(error); return Float.NaN }
            return try {
                val result = target.javaClass.getMethod("getFloatProperty", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                    .invoke(target, property, area)
                (result as? Number)?.toFloat()?.takeIf { it.isFinite() } ?: Float.NaN
            } catch (error: Exception) { note(error); Float.NaN }
        }

        private fun unpack(value: Any?): Float {
            if (value == null) return Float.NaN
            if (value is Number) return value.toFloat().takeIf { it.isFinite() } ?: Float.NaN
            try {
                val status = value.javaClass.getMethod("getStatus").invoke(value) as? Number
                if (status != null && status.toInt() != 0) { failure = "车辆属性状态不可用（${status.toInt()}）"; return Float.NaN }
            } catch (_: NoSuchMethodException) { }
            val raw = try { value.javaClass.getMethod("getValue").invoke(value) }
                catch (_: NoSuchMethodException) { value.javaClass.getMethod("getFloatValue").invoke(value) }
            return (raw as? Number)?.toFloat()?.takeIf { it.isFinite() } ?: Float.NaN
        }

        private fun note(error: Throwable) {
            val cause = if (error is InvocationTargetException) error.targetException else error
            failure = if (cause is SecurityException) "无车辆数据读取权限：${cause.message.orEmpty()}" else "Car API：${cause.message ?: cause.javaClass.simpleName}"
        }
        fun error(): String = failure
        fun propertyManager(): Any? = manager
        fun close() {
            val previous = car
            manager = null
            car = null
            if (previous != null) try { previous.javaClass.getMethod("disconnect").invoke(previous) } catch (_: Exception) { }
        }
    }

    private class ShellApi {
        private var failure = ""
        private var unsupported = false
        fun get(property: Int, area: Int): Float {
            if (unsupported || Thread.currentThread().isInterrupted) return Float.NaN
            val result = Collector.run("cmd car_service property get $property $area", 1500, 8192)
            val lower = result.out.lowercase(Locale.ROOT)
            if (listOf("can't find service", "unknown command", "no shell command implementation", "usage").any { it in lower }) unsupported = true
            val value = if (result.code == 0 && !result.timeout) CarValueParser.parse(result.out) else Float.NaN
            if (!value.isFinite()) failure = when {
                unsupported -> "cmd car_service 未提供可读属性接口"
                "denied" in lower || "securityexception" in lower -> "无 shell 车辆属性读取权限"
                result.timeout -> "车辆属性读取超时"
                else -> "cmd 未返回状态可用的明确数值"
            }
            return value
        }
        fun error(): String = failure
    }

    @JvmStatic fun probe(context: Context): String = buildString {
        append("车机数据接入自检（只读）\nandroid.car.jar: ${if (File(CAR_JAR).isFile) "存在" else "不存在"}\n")
        for (permission in listOf("CAR_SPEED", "CAR_MILEAGE", "CAR_ENERGY", "CAR_TIRES", "CAR_INFO", "CAR_VENDOR_EXTENSION"))
            append("android.car.permission.$permission: ${if (Collector.granted(context, "android.car.permission.$permission")) "已授予" else "未授予"}\n")
        val api = CarApi.open(context)
        try {
            append("CarPropertyManager: ${if (api.ready()) "可用" else "不可用 ${api.error()}"}\n")
            if (api.ready()) {
                append("速度(km/h): ${format(CarReadingConversions.speed(api.readFloat(PROP_SPEED_DISPLAY, 0), api.readFloat(PROP_SPEED, 0)))}\n")
                append("总里程(km): ${format(api.readFloat(PROP_ODOMETER, 0))}\n")
                append("油量(%): ${format(CarReadingConversions.fuelPercent(api.readFloat(PROP_FUEL, 0), api.readFloat(PROP_FUEL_CAPACITY, 0)))}\n")
                append("续航(km): ${format(CarReadingConversions.rangeKm(api.readFloat(PROP_RANGE, 0)))}\n")
                append("左前胎压(bar): ${format(CarReadingConversions.tireBar(api.readFloat(PROP_TIRE, AREA_FL)))}\n")
            }
        } finally { api.close() }
        val shell = ShellApi()
        val value = shell.get(PROP_SPEED, 0)
        append("cmd car_service property get: ${if (value.isFinite()) "可读 $value" else "不可用 ${shell.error()}"}\n")
        append("单位按标准 AAOS 属性合同换算；厂商实现尚未连接实测，缺少油箱容量时不显示百分比。\n")
        append("无可用属性时保持未接入；转速、水温、档位不生成模拟值。\n")
    }

    private fun format(value: Float): String = if (value.isFinite()) "%.2f".format(Locale.CHINA, value) else "—"
}
