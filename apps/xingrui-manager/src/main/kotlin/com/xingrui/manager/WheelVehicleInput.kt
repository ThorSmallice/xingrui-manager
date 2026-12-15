package com.xingrui.manager

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy

/** Passive CarPropertyManager subscriptions, owned exclusively by the foreground wheel guide. */
internal class WheelVehicleInput(private val context: Context) : AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var closed = false
    private var api: CarData.CarApi? = null
    private var manager: Any? = null
    private var callback: Any? = null
    private var unregister: java.lang.reflect.Method? = null

    // Only wheel media controls from the captured catalog. Initial property snapshots are not gestures.
    fun open(onSample: (WheelInputSample) -> Unit): String {
        val connection = CarData.CarApi.open(context)
        api = connection
        if (closed) { close(); return "车辆通道已停止" }
        val target = connection.propertyManager() ?: return "车辆通道不可用 ${connection.error()}"
        manager = target
        val register = target.javaClass.methods.firstOrNull {
            it.name in setOf("registerCallback", "registerListener") && it.parameterCount == 3 &&
                it.parameterTypes[0].isInterface && it.parameterTypes[1] == Int::class.javaPrimitiveType &&
                it.parameterTypes[2] == Float::class.javaPrimitiveType
        } ?: return "车辆通道未提供属性监听接口"
        val listenerType = register.parameterTypes[0]
        unregister = target.javaClass.methods.firstOrNull {
            it.name in setOf("unregisterCallback", "unregisterListener") && it.parameterTypes.contentEquals(arrayOf(listenerType))
        } ?: return "车辆通道未提供取消监听接口"
        val ids = setOf(557872225, 557872226, 557872227, 557872228, 557872232, 557872532, 557872805, 557872815)
        val tracker = WheelPropertyChanges(ids)
        val since = SystemClock.elapsedRealtimeNanos()
        val listener = Proxy.newProxyInstance(listenerType.classLoader, arrayOf(listenerType)) { proxy, method, args ->
            when (method.name) {
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.firstOrNull()
                "toString" -> "XingRuiWheelReadOnlyListener"
                "onChangeEvent" -> {
                    val value = args?.firstOrNull()
                    if (!closed && value != null) runCatching {
                        val type = value.javaClass
                        val property = (type.getMethod("getPropertyId").invoke(value) as Number).toInt()
                        val area = (type.getMethod("getAreaId").invoke(value) as Number).toInt()
                        val status = (type.getMethod("getStatus").invoke(value) as Number).toInt()
                        val timestamp = (type.getMethod("getTimestamp").invoke(value) as Number).toLong()
                        val raw = type.getMethod("getValue").invoke(value) as? Number
                        if (raw != null) main.post {
                            if (!closed && tracker.accept(property, area, status, raw.toInt(), timestamp, since)) {
                                onSample(WheelInputSample("vehicle-property", propertyId = property, propertyValue = raw.toInt(),
                                    propertyTimestampNanos = timestamp, eventTimeMs = SystemClock.uptimeMillis()))
                            }
                        }
                    }
                    null
                }
                else -> null
            }
        }
        callback = listener
        var count = 0
        var failure = ""
        for (property in ids) {
            if (closed) break
            try { if (register.invoke(target, listener, property, 0f) != false) count++ }
            catch (error: Exception) {
                val cause = if (error is InvocationTargetException) error.targetException else error
                failure = if (cause is SecurityException) "缺少车辆扩展读取权限" else cause.javaClass.simpleName
            }
        }
        if (closed) close()
        return if (count > 0) "车辆只读通道已订阅 $count 项，等待属性变化" else "车辆通道不可用 $failure"
    }

    override fun close() {
        closed = true
        val target = manager
        val listener = callback
        if (target != null && listener != null) runCatching { unregister?.invoke(target, listener) }
        callback = null
        manager = null
        api?.close()
        api = null
    }
}

/** Static mappings, first deliveries, old timestamps and duplicate values never become gestures. */
internal class WheelPropertyChanges(private val ids: Set<Int>) {
    private val values = mutableMapOf<Int, Pair<Int, Long>>()
    fun accept(property: Int, area: Int, status: Int, value: Int, timestamp: Long, since: Long): Boolean {
        if (property !in ids || area != 0 || status != 0 || timestamp <= 0) return false
        val previous = values[property]
        if (previous != null && timestamp <= previous.second) return false
        values[property] = value to timestamp
        return previous != null && timestamp >= since && value != previous.first
    }
}
