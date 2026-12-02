package com.script.rhino

import org.mozilla.javascript.Context

/** Rhino 1.9 移除了 VMBridge，当前 Context 的线程本地变量改为 Context.currentContext 字段；挂到协程上下文时仍需通过反射取得同一个 ThreadLocal。 */
object RhinoContextLocal {
    @Suppress("UNCHECKED_CAST")
    val contextLocal: ThreadLocal<Any> by lazy {
        Context::class.java.getDeclaredField("currentContext").apply { isAccessible = true }.get(null) as ThreadLocal<Any>
    }
}
