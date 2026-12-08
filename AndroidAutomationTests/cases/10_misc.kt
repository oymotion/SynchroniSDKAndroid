package com.oymotion.sensorcapiktdemo.automation

import com.oymotion.sensor.ble.SensorBleBridge
import com.oymotion.sensor.capi.*
import com.oymotion.sensorcapiktdemo.TestConfig
import com.oymotion.sensorcapiktdemo.cerelaxpro.CerelaxSpec
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.CopyOnWriteArrayList

private const val CHAPTER = "10_底层接口与边界"

/** 确保 profile 处于未连接态（避免复用 profile 时上一用例残留连接影响「未连接」断言）。 */
private suspend fun TestContext.ensureDisconnected(p: SensorProfile) {
    if (p.getDeviceState() == DeviceState.DISCONNECTED) return
    runCatching { p.disconnect() }
    waitFor(
        { p.getDeviceState() == DeviceState.DISCONNECTED },
        TestConfig.READY_TIMEOUT_MS,
        "回到 DISCONNECTED",
    )
}

val miscCases = listOf(
    // =====================================================================================
    // 负向/边界（与 Instrumentation CerelaxBoundaryTest 原骨架逐条对应）
    // =====================================================================================
    auto("MISC-BND-001", "getSensor 空/非法/未创建 MAC 返回 null", CHAPTER, Priority.P1) {
        check(controller.getSensor("") == null, "空 MAC 应返回 null")
        check(controller.getSensor("INVALID_MAC") == null, "格式非法 MAC 应返回 null")
        // 00:00:00:00:00:00 格式合法，09 章 ASYNC-FUNC-002 会 requireSensor 创建它，
        // 全量跑时它属于"已创建"，因此这里改用从未被 require 过的合法 MAC。
        check(
            controller.getSensor("FF:FF:FF:FF:FF:FE") == null,
            "未创建过的合法 MAC 应返回 null（README：getSensor 未创建时返回 null）",
        )
        "null as expected"
    },

    auto("MISC-BND-002", "未连接时 getDeviceInfo 不崩溃（null 或缓存值）", CHAPTER, Priority.P1, 120_000) {
        val p = requireTarget()
        ensureDisconnected(p)
        // README 只约定 READY + init 后 DeviceInfo 有效，未承诺断开后清空；
        // SDK 可能返回 null，也可能返回上次缓存的 DeviceInfo，两者都接受。
        val info = p.getDeviceInfo()
        log("断开后 getDeviceInfo -> ${info?.modelName ?: "null"}")
        if (info != null) {
            check(info.modelName.orEmpty().isNotBlank(), "返回缓存时应是有效 DeviceInfo")
        }
        "info=${info?.modelName ?: "null"}"
    },

    // 未连接 init 属状态机保护，失败即视为真 bug，优先级 P0。
    auto("MISC-BND-003", "未连接时 init 返回 false", CHAPTER, Priority.P0, 120_000) {
        val p = requireTarget()
        ensureDisconnected(p)
        check(
            !p.init(
                TestConfig.PACKAGE_SAMPLE_COUNT,
                TestConfig.INIT_TIMEOUT_MS,
                TestConfig.POWER_REFRESH_MS,
            ),
            "未连接时 init 应返回 false",
        )
        "init rejected"
    },

    // =====================================================================================
    // MISC-FUNC-001..008（对应 Instrumentation CerelaxBoundaryTest 的 @Test 方法）
    // =====================================================================================

    // MISC-FUNC-001：连续多批 SensorData 的 startSampleIndex 存在且为非负整数。
    auto(
        "MISC-FUNC-001", "SensorData.startSampleIndex 存在且非负", CHAPTER, Priority.P1,
        180_000, requires = setOf("NTF_EEG"),
    ) {
        val p = connected()
        val indices = CopyOnWriteArrayList<Int>()
        p.setOnDataListener { _, list ->
            for (d in list) {
                if (d.sampleCount > 0) indices.add(d.startSampleIndex)
            }
        }

        check(p.startDataNotification(), "startDataNotification 返回 false")
        try {
            waitFor({ indices.size >= 3 }, TestConfig.DATA_TIMEOUT_MS, ">=3 批数据")
        } finally {
            runCatching { p.stopDataNotification() }
        }

        check(indices.size >= 3, "应收到 >=3 批数据，实际=${indices.size}")
        indices.forEachIndexed { i, v ->
            check(v >= 0, "startSampleIndex 应 >= 0（批[$i]=$v）")
        }
        "batches=${indices.size}"
    },

    // MISC-FUNC-002：DeviceState.INVALID 常量存在；未连接 init 不生效；状态机可恢复。
    // 注意：INVALID 的真实触发路径属手工 semi-auto 用例（可能不可达），本自动用例只做
    // 常量/状态机冒烟，不宣称验证「进入 INVALID」。
    auto(
        "MISC-FUNC-002", "DeviceState.INVALID 常量存在 + 未连接 init 被拒 + 状态机可恢复（不含 INVALID 触发）",
        CHAPTER, Priority.P2, 180_000,
    ) {
        // DeviceState / DataType 是 Java int 常量类（非 Kotlin enum），用 nameOf 做名称解析冒烟。
        check(DeviceState.nameOf(DeviceState.INVALID).isNotBlank(), "nameOf(INVALID) 不应为空")
        check(DataType.NTF_EEG != DataType.NTF_PPG, "DataType int 常量应互不相同")
        check(DataType.nameOf(DataType.NTF_EEG).isNotBlank(), "DataType.nameOf(NTF_EEG) 不应为空")

        val p = requireTarget()
        ensureDisconnected(p)

        // 未连接时 init：不应返回 true，且 SDK 不崩溃（返回 false / 抛异常均可接受）。
        val ret: Boolean? = try {
            p.init(
                TestConfig.PACKAGE_SAMPLE_COUNT,
                TestConfig.INIT_TIMEOUT_MS,
                TestConfig.POWER_REFRESH_MS,
            )
        } catch (e: Exception) {
            log("未连接 init 抛异常 ${e.javaClass.simpleName}")
            null
        }
        check(ret != true, "未连接时 init 不应返回 true（实际=$ret）")

        // 正常连接 → Ready → 断开 → Disconnected（验证状态机可恢复）。
        check(p.connect(), "connect 失败")
        waitFor({ p.isReady() }, TestConfig.READY_TIMEOUT_MS, "设备 Ready")
        check(
            p.getDeviceState() == DeviceState.READY,
            "Ready 后 deviceState 应为 READY，实际=${DeviceState.nameOf(p.getDeviceState())}",
        )
        p.disconnect()
        waitFor(
            { p.getDeviceState() == DeviceState.DISCONNECTED },
            TestConfig.READY_TIMEOUT_MS,
            "回到 DISCONNECTED",
        )
        "state machine recovered"
    },

    // MISC-FUNC-003：DeviceInfo 能力字段完整，且各流通道数与 spec（单一事实来源）一致。
    auto(
        "MISC-FUNC-003", "DeviceInfo 能力字段完整且与 spec 一致", CHAPTER, Priority.P1,
        180_000,
    ) {
        val info = connected().getDeviceInfo()
            ?: throw AssertionError("getDeviceInfo() 不应返回 null")

        check(info.modelName.isNotBlank(), "modelName 应为非空字符串，实际='${info.modelName}'")

        // AAR 暴露的全部能力字段均为 public 字段（非 getter），逐项断言合法。
        val channelCounts = listOf(
            "emg" to info.emgChannelCount, "eeg" to info.eegChannelCount, "ecg" to info.ecgChannelCount,
            "brth" to info.brthChannelCount, "acc" to info.accChannelCount, "gyro" to info.gyroChannelCount,
            "mag" to info.magChannelCount, "angle" to info.angleChannelCount, "imu" to info.imuChannelCount,
            "euler" to info.eulerChannelCount, "quat" to info.quatChannelCount, "gest" to info.gestChannelCount,
            "ppg" to info.ppgChannelCount, "spo2" to info.spo2ChannelCount, "impe" to info.impeChannelCount,
        )
        for ((name, v) in channelCounts) {
            check(v >= 0, "$name ChannelCount 应 >= 0，实际=$v")
        }

        val sampleRates = listOf(
            "emg" to info.emgSampleRate, "eeg" to info.eegSampleRate, "ecg" to info.ecgSampleRate,
            "brth" to info.brthSampleRate, "acc" to info.accSampleRate, "gyro" to info.gyroSampleRate,
            "mag" to info.magSampleRate, "angle" to info.angleSampleRate, "imu" to info.imuSampleRate,
            "euler" to info.eulerSampleRate, "quat" to info.quatSampleRate, "gest" to info.gestSampleRate,
            "ppg" to info.ppgSampleRate, "spo2" to info.spo2SampleRate, "impe" to info.impeSampleRate,
        )
        for ((name, v) in sampleRates) {
            check(v >= 0f, "$name SampleRate 应 >= 0，实际=$v")
        }

        // AAR 其余公开字段（字符串非空 / 数值非负），覆盖完整字段面。
        check(info.deviceName.isNotBlank(), "deviceName 应为非空")
        check(info.firmwareVersion.isNotBlank(), "firmwareVersion 应为非空")
        val extendedNums = listOf(
            "mtuSize" to info.mtuSize.toLong(), "emgGain" to info.emgGain.toLong(),
            "eegGain" to info.eegGain.toLong(), "ecgGain" to info.ecgGain.toLong(),
            "peripheralLatency" to info.peripheralLatency.toLong(),
            "supervisionTimeoutMs" to info.supervisionTimeoutMs.toLong(),
        )
        for ((name, v) in extendedNums) {
            check(v >= 0, "$name 应 >= 0，实际=$v")
        }
        val extendedFloats = listOf(
            "emgMaxSampleRate" to info.emgMaxSampleRate, "eegMaxSampleRate" to info.eegMaxSampleRate,
            "ecgMaxSampleRate" to info.ecgMaxSampleRate, "connectionIntervalMs" to info.connectionIntervalMs,
        )
        for ((name, v) in extendedFloats) {
            check(v >= 0f, "$name 应 >= 0，实际=$v")
        }

        // 型号差异只来自 spec：支持流通道数必须一致，不支持流必须为 0（不写死具体型号数值）。
        val spec = TestConfig.targetSpec()
        check(spec.streams.isNotEmpty(), "目标型号未注册任何流规格")
        for ((key, expected) in spec.streams) {
            val actual = CerelaxSpec.channelCount(info, key)
            if (expected.supported && expected.channels > 0) {
                check(
                    actual == expected.channels,
                    "$key 通道数应与 spec 一致（期望=${expected.channels} 实际=$actual）",
                )
            } else {
                check(actual == 0, "$key 在 spec 中不支持，通道数应为 0（实际=$actual）")
            }
        }
        "model=${info.modelName} streams=${spec.streams.size}"
    },

    // MISC-FUNC-004：onSuspend（App 退后台通知）重复调用不崩溃、不抛异常。auto（无需设备）。
    auto("MISC-FUNC-004", "onSuspend 重复调用不抛异常", CHAPTER, Priority.P1) {
        try {
            controller.onSuspend()
            controller.onSuspend()
        } catch (e: Exception) {
            throw AssertionError("onSuspend 不应抛异常: ${e.javaClass.simpleName}: ${e.message}")
        }
        "onSuspend x2 OK"
    },

    // 原 SensorAlgo 算法模块用例已随 1.5.0 公共 SDK 移除而删除。

    // MISC-FUNC-005：1.5.0 新增的动态库加载入口与 BuildConfig 版本常量。auto（无需设备）。
    auto("MISC-FUNC-005", "loadSensorLibrary 幂等且 AAR 版本常量正确", CHAPTER, Priority.P1) {
        // 1.5.0 起 native 库由 SensorBleBridge 静态块反射读 BuildConfig 后加载；
        // 显式重复调用应幂等（同一库重复 loadLibrary 不抛异常）。
        SensorBleBridge.loadSensorLibrary()
        SensorBleBridge.loadSensorLibrary()
        check(
            BuildConfig.SENSOR_LIBRARY_NAME == "sensor",
            "SENSOR_LIBRARY_NAME 应为 sensor，实际=${BuildConfig.SENSOR_LIBRARY_NAME}",
        )
        check(
            BuildConfig.SENSOR_JNI_LIBRARY_NAME == "sensorcapi_jni",
            "SENSOR_JNI_LIBRARY_NAME 应为 sensorcapi_jni，实际=${BuildConfig.SENSOR_JNI_LIBRARY_NAME}",
        )
        check(!BuildConfig.DEBUG, "BuildConfig.DEBUG 应为 false（release AAR），实际=${BuildConfig.DEBUG}")
        check(
            BuildConfig.BUILD_TYPE == "release",
            "BuildConfig.BUILD_TYPE 应为 release，实际=${BuildConfig.BUILD_TYPE}",
        )
        check(
            BuildConfig.LIBRARY_PACKAGE_NAME == "com.oymotion.sensor.capi",
            "LIBRARY_PACKAGE_NAME 应为 com.oymotion.sensor.capi，实际=${BuildConfig.LIBRARY_PACKAGE_NAME}",
        )
        check(
            !java.lang.reflect.Modifier.isFinal(SensorProfile::class.java.modifiers),
            "SensorProfile 自 1.5.0 起应为可继承类（不再 final）",
        )
        val version = controller.version
        check(
            version.startsWith(TestConfig.EXPECTED_SDK_VERSION_PREFIX),
            "getVersion 应以 ${TestConfig.EXPECTED_SDK_VERSION_PREFIX} 开头，实际=$version",
        )
        "loadSensorLibrary x2 OK, version=$version"
    },

    // MISC-FUNC-006：DataType 全枚举 nameOf 映射完整且常量值唯一。auto（无需设备）。
    auto("MISC-FUNC-006", "DataType 全枚举 nameOf 映射完整且值唯一", CHAPTER, Priority.P1) {
        val types = listOf(
            DataType.NTF_ACC, DataType.NTF_GYRO, DataType.NTF_MAG, DataType.NTF_EULER,
            DataType.NTF_QUATERNION, DataType.NTF_GEST, DataType.NTF_EMG, DataType.NTF_ANGLE,
            DataType.NTF_EEG, DataType.NTF_ECG, DataType.NTF_IMPEDANCE, DataType.NTF_IMU,
            DataType.NTF_ADS, DataType.NTF_BRTH, DataType.NTF_IMPEDANCE_EXT, DataType.NTF_SPO2,
            DataType.NTF_PPG,
        )
        check(types.distinct().size == types.size, "DataType 常量值应互不相同")
        for (t in types) {
            val name = DataType.nameOf(t)
            check(name.isNotBlank(), "DataType.nameOf($t) 不应为空")
            check(name.startsWith("NTF_"), "DataType.nameOf($t) 应以 NTF_ 开头，实际='$name'")
        }
        "types=${types.size} all mapped"
    },

    // MISC-FUNC-007：DeviceState 全枚举 nameOf 映射完整且常量值唯一。auto（无需设备）。
    auto("MISC-FUNC-007", "DeviceState 全枚举 nameOf 映射完整且值唯一", CHAPTER, Priority.P1) {
        val states = listOf(
            DeviceState.DISCONNECTED, DeviceState.CONNECTING, DeviceState.CONNECTED,
            DeviceState.READY, DeviceState.DISCONNECTING, DeviceState.INVALID,
        )
        check(states.distinct().size == states.size, "DeviceState 常量值应互不相同")
        for (s in states) {
            check(DeviceState.nameOf(s).isNotBlank(), "DeviceState.nameOf($s) 不应为空")
        }
        "states=${states.size} all mapped"
    },

    // MISC-BND-004：未连接时 fetchDeviceInfo 不崩溃（抛异常 / 空 modelName / 超时均接受）。
    auto("MISC-BND-004", "未连接时 fetchDeviceInfo 不崩溃（抛异常或空 modelName）", CHAPTER, Priority.P1, 120_000) {
        val p = requireTarget()
        ensureDisconnected(p)
        // fetchDeviceInfo 为 AAR suspend 扩展，未连接时原生可能不回调，这里强制限时兜底
        val outcome = withTimeoutOrNull(TestConfig.READY_TIMEOUT_MS + 2_000L) {
            runCatching { p.fetchDeviceInfo(3000) }
                .fold(
                    onSuccess = { "info:${it.modelName}" },
                    onFailure = { e -> "threw:${e.javaClass.simpleName}" },
                )
        } ?: "timeout"
        outcome
    },

    // MISC-BND-005：SensorData.info()/samples() 返回非空且与取值一致（info 头已正确解析）。
    auto("MISC-BND-005", "SensorData.info()/samples() 返回非空且取值一致", CHAPTER, Priority.P1, 120_000) {
        val d = captureBatch(requireTarget())
        val info = d.info()
        val samples = d.samples()
        check(info != null && samples != null, "info()/samples() 不应返回 null")
        check(d.channelCount > 0, "channelCount 应 > 0")
        check(d.sampleCount > 0, "sampleCount 应 > 0")
        "info=${info.remaining()}B samples=${samples.remaining()}B channels=${d.channelCount} samples=${d.sampleCount}"
    },

    // MISC-FUNC-008：fetchDeviceInfo 刷新后 getDeviceInfo 返回一致缓存（modelName 相同）。
    auto("MISC-FUNC-008", "fetchDeviceInfo 刷新后 getDeviceInfo 缓存一致", CHAPTER, Priority.P1, 120_000) {
        val p = connected()
        val cached = p.getDeviceInfo()
            ?: throw AssertionError("getDeviceInfo() 不应返回 null")
        val fetched = withTimeoutOrNull(TestConfig.READY_TIMEOUT_MS + 2_000L) {
            runCatching { p.fetchDeviceInfo(3000) }.getOrNull()
        } ?: throw AssertionError("fetchDeviceInfo 超时或失败")
        check(
            fetched.modelName == cached.modelName,
            "fetchDeviceInfo 后缓存 modelName 应一致（cached='${cached.modelName}' fetched='${fetched.modelName}'）",
        )
        "model=${fetched.modelName}"
    },

    // MISC-FUNC-009：起流后 onSuspend 通知不应停流（数据持续到达）。人工切后台场景见手工 SYS-ROB-005。
    auto("MISC-FUNC-009", "起流后 onSuspend 不导致停流", CHAPTER, Priority.P1, 120_000) {
        val p = connected()
        val batches = CopyOnWriteArrayList<SensorData>()
        p.setOnDataListener { _, list ->
            for (d in list) if (d.sampleCount > 0) batches.add(d)
        }
        check(p.startDataNotification(), "startDataNotification 失败")
        try {
            waitFor({ batches.isNotEmpty() }, TestConfig.DATA_TIMEOUT_MS, "onSuspend 前收到首批数据")
            val before = batches.size
            controller.onSuspend()
            // onSuspend 是退后台通知，不应停止已建立的数据流
            waitFor({ batches.size > before }, TestConfig.DATA_TIMEOUT_MS, "onSuspend 后数据持续到达")
        } finally {
            runCatching { p.stopDataNotification() }
        }
        "onSuspend 后数据持续到达（${batches.size} 批）"
    },

    // MISC-FUNC-010：SensorController.getParam（Controller 级参数）回调式。auto（无需设备）。
    // 回调 OnParamListener.onParam(value, errorMsg)：第一个参数才是值，第二个是错误信息。
    auto("MISC-FUNC-010", "SensorController.getParam(BACK_END) 回调式", CHAPTER, Priority.P1, 60_000) {
        val results = CopyOnWriteArrayList<String>()
        controller.getParam("BACK_END") { value, errorMsg ->
            results.add(if (errorMsg.isNullOrBlank()) value else "Error: $errorMsg")
        }
        waitFor({ results.isNotEmpty() }, 10_000, "Controller.getParam(BACK_END) 回调")
        val result = results.first()
        check(result.isNotBlank(), "getParam(BACK_END) 应返回非空结果")
        check(!result.startsWith("Error"), "getParam(BACK_END) 不应报错，实际=$result")
        "getParam(BACK_END) -> $result"
    },

    // MISC-FUNC-011：getSensors 返回全部已创建 profile。
    auto("MISC-FUNC-011", "getSensors 返回全部已创建 profile", CHAPTER, Priority.P1, 60_000) {
        val p = requireTarget()
        val sensors = controller.getSensors()
        check(sensors.any { it === p }, "getSensors 应包含刚 requireSensor 的 profile")
        "sensors=${sensors.size}"
    },

    // MISC-FUNC-012：Java 回调式重载（connect/init/getBatteryLevel/setParam/disconnect）。
    auto("MISC-FUNC-012", "Java 回调式重载 connect/init/getBatteryLevel/setParam", CHAPTER, Priority.P1, 180_000) {
        val p = requireTarget()
        ensureDisconnected(p)
        try {
            val connectRes = CopyOnWriteArrayList<String>()
            p.connect { code, msg -> connectRes.add("code=$code msg=$msg") }
            waitFor({ connectRes.isNotEmpty() }, TestConfig.CONNECT_TIMEOUT_MS, "connect 回调")
            waitFor({ p.isReady() }, TestConfig.READY_TIMEOUT_MS, "设备 Ready")
            val initRes = CopyOnWriteArrayList<String>()
            p.init(TestConfig.PACKAGE_SAMPLE_COUNT, TestConfig.POWER_REFRESH_MS) { code, msg ->
                initRes.add("code=$code msg=$msg")
            }
            waitFor({ initRes.isNotEmpty() }, TestConfig.INIT_TIMEOUT_MS.toLong(), "init 回调")
            val battRes = CopyOnWriteArrayList<String>()
            p.getBatteryLevel { power, msg -> battRes.add("power=$power msg=$msg") }
            waitFor({ battRes.isNotEmpty() }, TestConfig.INIT_TIMEOUT_MS.toLong(), "getBatteryLevel 回调")
            // setParam 回调重载：设回当前值，只验证回调触发、不改变设备状态。
            // getParam("NTF") 会列出设备全量默认流（含本机不支持的项），只从 spec 支持的流里选 key。
            val ntf = p.getParam("NTF")
            val supportedKeys = CerelaxSpec.supportedStreamKeys(TestConfig.targetSpec())
                .map { CerelaxSpec.paramKey(it) }
                .toSet()
            val (key, value) = CerelaxSpec.parseSwitchList(ntf).firstOrNull { it.first in supportedKeys }
                ?: throw AssertionError("设备 getParam(NTF) 中无可切换的支持流，无法测 setParam 回调，实际=$ntf")
            val paramRes = CopyOnWriteArrayList<String>()
            p.setParam(key, value) { v, errorMsg ->
                paramRes.add(if (errorMsg.isNullOrBlank()) v else errorMsg)
            }
            waitFor({ paramRes.isNotEmpty() }, TestConfig.INIT_TIMEOUT_MS.toLong(), "setParam 回调")
            check(!paramRes.first().startsWith("Error"), "setParam($key,$value) 不应报错，实际=${paramRes.first()}")
            val discRes = CopyOnWriteArrayList<String>()
            p.disconnect { code, msg -> discRes.add("code=$code msg=$msg") }
            waitFor({ discRes.isNotEmpty() }, TestConfig.CONNECT_TIMEOUT_MS, "disconnect 回调")
            "connect=${connectRes.first()} init=${initRes.first()} battery=${battRes.first()} setParam($key=$value)"
        } finally {
            runCatching { if (p.getDeviceState() != DeviceState.DISCONNECTED) p.disconnect() }
        }
    },
)
