package com.oymotion.sensorcapiktdemo.cerelaxpro

import android.Manifest
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import com.oymotion.sensor.ble.SensorBleBridge
import com.oymotion.sensor.capi.*
import com.oymotion.sensorcapiktdemo.TestConfig
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Cerelax 10 底层接口与边界补充（对应 Manual Cases 的 MISC-FUNC-* / MISC-BND-*）。
 *
 * Android AAR 的 [SensorData]/[SensorData.Sample] 不可变，bin 落盘/解析由
 * [SensorController.replayBinFile] / [SensorController.parseBinToCsv] 承担。
 *   - `startSampleIndex` 为 [SensorData] 的 public final int 字段；`DeviceState.INVALID` 为常量；
 *     [DeviceInfo] 的能力字段为 public 字段（Kotlin 直接属性访问）。
 */
@RunWith(AndroidJUnit4::class)
class CerelaxBoundaryTest {

    @get:Rule
    val permissionRule: GrantPermissionRule = GrantPermissionRule.grant(
        Manifest.permission.BLUETOOTH_SCAN,
        Manifest.permission.BLUETOOTH_CONNECT
    )

    private lateinit var controller: SensorController

    @Before
    fun setUp() {
        controller = SensorController.getInstance()
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        controller.registerBleBridge(context)
        TestConfig.bind(context)
    }

    // =====================================================================================
    // 内部辅助
    // =====================================================================================

    private suspend fun requireTarget(): BleDevice =
        CerelaxTestSupport.scanTargetWithRetry(controller) ?: throw AssertionError(
            "未扫描到目标设备（TARGET_IDENTITY=${TestConfig.TARGET_IDENTITY}），请确认设备开机在范围内"
        )

    private suspend fun connectReady(device: BleDevice): SensorProfile =
        CerelaxTestSupport.connectReady(controller, device) ?: throw AssertionError("连接未就绪")

    private suspend fun init(p: SensorProfile): Boolean =
        p.init(
            TestConfig.PACKAGE_SAMPLE_COUNT,
            TestConfig.INIT_TIMEOUT_MS,
            TestConfig.POWER_REFRESH_INTERVAL_MS
        )

    // =====================================================================================
    // 负向/边界（原有骨架）
    // =====================================================================================

    /** MISC-*：getSensor 对空/非法 MAC 返回 null。 */
    @Test
    fun miscBnd001_getSensor_invalidMac_returnsNull() {
        assertNull("空 MAC 应返回 null", controller.getSensor(""))
        assertNull("非法 MAC 应返回 null", controller.getSensor("00:00:00:00:00:00"))
    }

    /** MISC-*：未连接时 getDeviceInfo 返回 null。 */
    @Test
    fun miscBnd002_getDeviceInfo_beforeConnect_returnsNull() {
        runBlocking {
            val device = requireTarget()
            val profile = controller.requireSensor(device.mac)!!
            assertNull("未连接时 getDeviceInfo 应为 null", profile.getDeviceInfo())
        }
    }

    /** MISC-*：未连接时 init 返回 false。 */
    @Test
    fun miscBnd003_init_beforeConnect_returnsFalse() {
        runBlocking {
            val device = requireTarget()
            val profile = controller.requireSensor(device.mac)!!
            assertTrue(
                "未连接时 init 应返回 false",
                !profile.init(TestConfig.PACKAGE_SAMPLE_COUNT, TestConfig.INIT_TIMEOUT_MS, TestConfig.POWER_REFRESH_INTERVAL_MS)
            )
        }
    }

    // =====================================================================================
    // MISC-FUNC-001..012 / MISC-BND-001..005
    // =====================================================================================

    /** MISC-FUNC-001：SensorData.startSampleIndex 属性存在且为非负整数。 */
    @Test(timeout = 300000)
    fun miscFunc001_startSampleIndex_nonNegative() = runBlocking<Unit> {
        val device = requireTarget()
        val p = connectReady(device)
        assertTrue("init 失败", init(p))

        val latch = CountDownLatch(1)
        val indices = CopyOnWriteArrayList<Int>()
        p.setOnDataListener { _, dataList ->
            for (d in dataList) {
                if (d.sampleCount > 0) indices.add(d.startSampleIndex)
            }
            if (indices.size >= 3) latch.countDown()
        }

        assertTrue("startDataNotification 失败", p.startDataNotification())
        latch.await(TestConfig.DATA_TIMEOUT_SEC, TimeUnit.SECONDS)
        p.stopDataNotification()

        assertTrue("应收到 >=3 批数据，实际=${indices.size}", indices.size >= 3)
        for ((i, v) in indices.withIndex()) {
            assertTrue("startSampleIndex 应 >= 0（批[$i]=$v）", v >= 0)
        }
        try { p.disconnect() } catch (_: Exception) {}
    }

    /** MISC-FUNC-002：DeviceState.INVALID 常量存在；异常 init 不崩溃，正常状态机可恢复。 */
    @Test(timeout = 300000)
    fun miscFunc002_deviceStateInvalid_existsAndNoCrash() = runBlocking<Unit> {
        // INVALID 为 public static final int，编译期即保证存在；此处仅做 nameOf 解析冒烟。
        assertNotNull("nameOf(INVALID) 不应为 null", DeviceState.nameOf(DeviceState.INVALID))

        val device = requireTarget()
        val p = controller.requireSensor(device.mac)!!

        // 未连接时 init：不应返回 true，且 SDK 不崩溃（返回 false / 抛异常均可接受）。
        val ret: Boolean? = try {
            p.init(TestConfig.PACKAGE_SAMPLE_COUNT, TestConfig.INIT_TIMEOUT_MS, TestConfig.POWER_REFRESH_INTERVAL_MS)
        } catch (e: Exception) {
            CerelaxTestSupport.log("未连接 init 抛异常 ${e.javaClass.simpleName}")
            null
        }
        assertTrue("未连接时 init 不应返回 true（实际=$ret）", ret != true)

        // 正常连接 → Ready → 断开 → Disconnected（验证状态机可恢复）。
        assertTrue("connect 失败", p.connect())
        assertTrue("未到达 Ready", CerelaxTestSupport.waitForReady(p))
        assertTrue("Ready 后 deviceState 应为 READY", p.getDeviceState() == DeviceState.READY)
        try { p.disconnect() } catch (_: Exception) {}
        assertTrue(
            "disconnect 后应回到 DISCONNECTED",
            CerelaxTestSupport.waitForState(p, DeviceState.DISCONNECTED)
        )
    }

    /** MISC-FUNC-003：DeviceInfo 能力字段完整性（Cerelax：EEG/PPG/SPO2/IMU/ACC/GYRO/IMPE > 0，EMG/ECG 等 == 0）。 */
    @Test(timeout = 300000)
    fun miscFunc003_deviceInfoCapabilityFields_complete() = runBlocking<Unit> {
        val device = requireTarget()
        val p = connectReady(device)
        assertTrue("init 失败", init(p))

        val info = p.getDeviceInfo()
        assertNotNull("getDeviceInfo() 不应返回 null", info)

        // 检查1：modelName 非空
        assertTrue("modelName 应为非空字符串，实际='${info.modelName}'", info.modelName.isNotBlank())

        // 检查2：所有 ChannelCount >= 0（覆盖 AAR 暴露的全部能力字段）
        val channelCounts = listOf(
            "emg" to info.emgChannelCount, "eeg" to info.eegChannelCount, "ecg" to info.ecgChannelCount,
            "brth" to info.brthChannelCount, "acc" to info.accChannelCount, "gyro" to info.gyroChannelCount,
            "mag" to info.magChannelCount, "angle" to info.angleChannelCount, "imu" to info.imuChannelCount,
            "euler" to info.eulerChannelCount, "quat" to info.quatChannelCount, "gest" to info.gestChannelCount,
            "ppg" to info.ppgChannelCount, "spo2" to info.spo2ChannelCount, "impe" to info.impeChannelCount,
        )
        for ((name, v) in channelCounts) {
            assertTrue("$name ChannelCount 应 >= 0，实际=$v", v >= 0)
        }

        // 检查3：所有 SampleRate >= 0
        val sampleRates = listOf(
            "emg" to info.emgSampleRate, "eeg" to info.eegSampleRate, "ecg" to info.ecgSampleRate,
            "brth" to info.brthSampleRate, "acc" to info.accSampleRate, "gyro" to info.gyroSampleRate,
            "mag" to info.magSampleRate, "angle" to info.angleSampleRate, "imu" to info.imuSampleRate,
            "euler" to info.eulerSampleRate, "quat" to info.quatSampleRate, "gest" to info.gestSampleRate,
            "ppg" to info.ppgSampleRate, "spo2" to info.spo2SampleRate, "impe" to info.impeSampleRate,
        )
        for ((name, v) in sampleRates) {
            assertTrue("$name SampleRate 应 >= 0，实际=$v", v >= 0f)
        }

        // AAR 其余公开字段（字符串非空 / 数值非负），覆盖完整字段面。
        assertTrue("deviceName 应为非空", info.deviceName.isNotBlank())
        assertTrue("firmwareVersion 应为非空", info.firmwareVersion.isNotBlank())
        val extendedNums = listOf(
            "mtuSize" to info.mtuSize.toLong(), "emgGain" to info.emgGain.toLong(),
            "eegGain" to info.eegGain.toLong(), "ecgGain" to info.ecgGain.toLong(),
            "peripheralLatency" to info.peripheralLatency.toLong(),
            "supervisionTimeoutMs" to info.supervisionTimeoutMs.toLong(),
        )
        for ((name, v) in extendedNums) {
            assertTrue("$name 应 >= 0，实际=$v", v >= 0)
        }
        val extendedFloats = listOf(
            "emgMaxSampleRate" to info.emgMaxSampleRate, "eegMaxSampleRate" to info.eegMaxSampleRate,
            "ecgMaxSampleRate" to info.ecgMaxSampleRate, "connectionIntervalMs" to info.connectionIntervalMs,
        )
        for ((name, v) in extendedFloats) {
            assertTrue("$name 应 >= 0，实际=$v", v >= 0f)
        }

        // 检查4：按 spec（单一事实来源）断言各流通道数——支持流必须与 spec 一致，不支持流必须为 0。
        // 型号差异只来自 spec，不在用例里写死 EEG==2 之类的数值。
        val spec = TestConfig.specForIdentity(TestConfig.TARGET_IDENTITY)
        for ((key, expected) in spec.streams) {
            val actual = CerelaxSpec.channelCount(info, key)
            if (expected.supported && expected.channels > 0) {
                assertEquals("$key 通道数应与 spec 一致", expected.channels, actual)
            } else {
                assertEquals("$key 在 spec 中不支持，通道数应为 0", 0, actual)
            }
        }

        try { p.disconnect() } catch (_: Exception) {}
    }

    /** MISC-FUNC-004：onSuspend（App 退后台通知）重复调用不崩溃、不抛异常。auto（无需设备）。 */
    @Test
    fun miscFunc004_onSuspend_idempotentNoCrash() {
        try {
            controller.onSuspend()
            controller.onSuspend()
            CerelaxTestSupport.log("onSuspend 重复调用无异常")
        } catch (e: Exception) {
            throw AssertionError("onSuspend 不应抛异常: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /** MISC-FUNC-005：loadSensorLibrary 幂等，BuildConfig 版本常量与 AAR 基线一致。auto（无需设备）。 */
    @Test
    fun miscFunc005_loadSensorLibrary_andBuildConfig() {
        // 1.5.0 起 native 库由 SensorBleBridge 静态块反射读 BuildConfig 后加载
        SensorBleBridge.loadSensorLibrary()
        SensorBleBridge.loadSensorLibrary()
        assertEquals("sensor", BuildConfig.SENSOR_LIBRARY_NAME)
        assertEquals("sensorcapi_jni", BuildConfig.SENSOR_JNI_LIBRARY_NAME)
        assertFalse("BuildConfig.DEBUG 应为 false（release AAR）", BuildConfig.DEBUG)
        assertEquals("release", BuildConfig.BUILD_TYPE)
        assertEquals("com.oymotion.sensor.capi", BuildConfig.LIBRARY_PACKAGE_NAME)
        assertTrue(
            "SensorProfile 自 1.5.0 起应为可继承类（不再 final）",
            !java.lang.reflect.Modifier.isFinal(SensorProfile::class.java.modifiers),
        )
        val sdk = controller.getVersion()
        assertTrue(
            "getVersion 应以 ${TestConfig.EXPECTED_SDK_VERSION_PREFIX} 开头，实际=$sdk",
            sdk.startsWith(TestConfig.EXPECTED_SDK_VERSION_PREFIX),
        )
    }

    /** MISC-FUNC-006：DataType 全枚举 nameOf 映射完整且常量值唯一。auto（无需设备）。 */
    @Test
    fun miscFunc006_dataTypeEnumMapping_complete() {
        val types = listOf(
            DataType.NTF_ACC, DataType.NTF_GYRO, DataType.NTF_MAG, DataType.NTF_EULER,
            DataType.NTF_QUATERNION, DataType.NTF_GEST, DataType.NTF_EMG, DataType.NTF_ANGLE,
            DataType.NTF_EEG, DataType.NTF_ECG, DataType.NTF_IMPEDANCE, DataType.NTF_IMU,
            DataType.NTF_ADS, DataType.NTF_BRTH, DataType.NTF_IMPEDANCE_EXT, DataType.NTF_SPO2,
            DataType.NTF_PPG,
        )
        assertEquals("DataType 常量值应互不相同", types.size, types.distinct().size)
        for (t in types) {
            val name = DataType.nameOf(t)
            assertTrue("DataType.nameOf($t) 不应为空", name.isNotBlank())
            assertTrue("DataType.nameOf($t) 应以 NTF_ 开头，实际='$name'", name.startsWith("NTF_"))
        }
    }

    /** MISC-FUNC-007：DeviceState 全枚举 nameOf 映射完整且常量值唯一。auto（无需设备）。 */
    @Test
    fun miscFunc007_deviceStateEnumMapping_complete() {
        val states = listOf(
            DeviceState.DISCONNECTED, DeviceState.CONNECTING, DeviceState.CONNECTED,
            DeviceState.READY, DeviceState.DISCONNECTING, DeviceState.INVALID,
        )
        assertEquals("DeviceState 常量值应互不相同", states.size, states.distinct().size)
        for (s in states) {
            assertTrue("DeviceState.nameOf($s) 不应为空", DeviceState.nameOf(s).isNotBlank())
        }
    }

    /** MISC-BND-004：未连接时 fetchDeviceInfo 不崩溃（抛异常 / 空 modelName / 超时均接受）。 */
    @Test(timeout = 300000)
    fun miscBnd004_fetchDeviceInfo_beforeConnect_noCrash() = runBlocking<Unit> {
        val device = requireTarget()
        val p = controller.requireSensor(device.mac)!!
        // fetchDeviceInfo 为 AAR suspend 扩展，未连接时原生可能不回调，这里强制限时兜底
        val outcome = withTimeoutOrNull(TestConfig.READY_TIMEOUT_MS + 2000L) {
            runCatching { p.fetchDeviceInfo(3000) }
                .fold(
                    onSuccess = { "info:${it.modelName}" },
                    onFailure = { e -> "threw:${e.javaClass.simpleName}" },
                )
        } ?: "timeout"
        CerelaxTestSupport.log("未连接 fetchDeviceInfo -> $outcome")
    }

    /** MISC-BND-005：SensorData.info()/samples() 返回非空且与取值一致。 */
    @Test(timeout = 300000)
    fun miscBnd005_sensorDataInfoSamples_nonEmpty() = runBlocking<Unit> {
        val device = requireTarget()
        val p = connectReady(device)
        assertTrue("init 失败", init(p))

        val latch = CountDownLatch(1)
        val got = CopyOnWriteArrayList<SensorData>()
        p.setOnDataListener { _, dataList ->
            for (d in dataList) {
                if (d.sampleCount > 0 && got.size < 1) got.add(d)
            }
            if (got.isNotEmpty()) latch.countDown()
        }
        assertTrue("startDataNotification 失败", p.startDataNotification())
        latch.await(TestConfig.DATA_TIMEOUT_SEC, TimeUnit.SECONDS)
        p.stopDataNotification()

        assertTrue("未收到数据", got.isNotEmpty())
        val d = got.first()
        val info = d.info()
        val samples = d.samples()
        assertNotNull("info() 不应返回 null", info)
        assertNotNull("samples() 不应返回 null", samples)
        assertTrue("channelCount 应 > 0", d.channelCount > 0)
        assertTrue("sampleCount 应 > 0", d.sampleCount > 0)
        CerelaxTestSupport.log(
            "info=${info.remaining()}B samples=${samples.remaining()}B channels=${d.channelCount} samples=${d.sampleCount}"
        )
        try { p.disconnect() } catch (_: Exception) {}
    }

    /** MISC-FUNC-008：fetchDeviceInfo 刷新后 getDeviceInfo 返回一致缓存（modelName 相同）。 */
    @Test(timeout = 300000)
    fun miscFunc008_fetchDeviceInfo_refreshesCacheConsistently() = runBlocking<Unit> {
        val device = requireTarget()
        val p = connectReady(device)
        assertTrue("init 失败", init(p))

        val cached = p.getDeviceInfo()
        assertNotNull("getDeviceInfo() 不应返回 null", cached)

        val fetched = withTimeoutOrNull(TestConfig.READY_TIMEOUT_MS + 2000L) {
            runCatching { p.fetchDeviceInfo(3000) }.getOrNull()
        }
        assertNotNull("fetchDeviceInfo 超时或失败", fetched)
        assertEquals("fetchDeviceInfo 后缓存 modelName 应一致", cached.modelName, fetched!!.modelName)

        try { p.disconnect() } catch (_: Exception) {}
    }

    /** MISC-FUNC-009：起流后 onSuspend 通知不应停流（数据持续到达）。人工切后台场景见手工 SYS-ROB-005。 */
    @Test(timeout = 300000)
    fun miscFunc009_onSuspend_keepsStreamAlive() = runBlocking<Unit> {
        val device = requireTarget()
        val p = connectReady(device)
        assertTrue("init 失败", init(p))

        val latch = CountDownLatch(1)
        val batches = CopyOnWriteArrayList<SensorData>()
        p.setOnDataListener { _, dataList ->
            for (d in dataList) {
                if (d.sampleCount > 0) batches.add(d)
            }
            latch.countDown()
        }
        assertTrue("startDataNotification 失败", p.startDataNotification())
        // onSuspend 前收到首批数据
        latch.await(TestConfig.DATA_TIMEOUT_SEC, TimeUnit.SECONDS)
        assertTrue("onSuspend 前应收到数据", batches.isNotEmpty())

        val before = batches.size
        controller.onSuspend()
        // onSuspend 是退后台通知，不应停止已建立的数据流
        val afterLatch = CountDownLatch(1)
        p.setOnDataListener { _, dataList ->
            for (d in dataList) if (d.sampleCount > 0) batches.add(d)
            if (batches.size > before) afterLatch.countDown()
        }
        assertTrue("onSuspend 后数据应持续到达", afterLatch.await(TestConfig.DATA_TIMEOUT_SEC, TimeUnit.SECONDS))
        p.stopDataNotification()
        try { p.disconnect() } catch (_: Exception) {}
    }

    /** MISC-FUNC-010：SensorController.getParam（Controller 级参数）回调式。auto（无需设备）。 */
    // 回调 OnParamListener.onParam(value, errorMsg)：第一个参数才是值，第二个是错误信息。
    @Test(timeout = 60000)
    fun miscFunc010_controllerGetParam_callback() {
        val latch = CountDownLatch(1)
        val results = CopyOnWriteArrayList<String>()
        controller.getParam("BACK_END") { value, errorMsg ->
            results.add(if (errorMsg.isNullOrBlank()) value else "Error: $errorMsg")
            latch.countDown()
        }
        assertTrue("getParam(BACK_END) 应在超时内回调", latch.await(10, TimeUnit.SECONDS))
        val result = results.first()
        assertTrue("getParam(BACK_END) 应返回非空结果", result.isNotBlank())
        assertFalse("getParam(BACK_END) 不应报错，实际=$result", result.startsWith("Error"))
        CerelaxTestSupport.log("Controller.getParam(BACK_END) -> $result")
    }

    /** MISC-FUNC-011：getSensors 返回全部已创建 profile。 */
    @Test(timeout = 60000)
    fun miscFunc011_getSensors_returnsAllProfiles() = runBlocking<Unit> {
        val device = requireTarget()
        val p = controller.requireSensor(device.mac)!!
        val sensors = controller.getSensors()
        // SensorProfile 未重写 equals，contains 即引用相等；用 === 与 Demo 侧口径一致
        assertTrue("getSensors 应包含刚 requireSensor 的 profile", sensors.any { it === p })
        CerelaxTestSupport.log("getSensors 返回 ${sensors.size} 个 profile")
    }

    /** MISC-FUNC-012：Java 回调式重载（connect/init/getBatteryLevel/setParam/disconnect）。 */
    @Test(timeout = 300000)
    fun miscFunc012_callbackOverloads_connectInitBatterySetParam() = runBlocking<Unit> {
        val device = requireTarget()
        val p = controller.requireSensor(device.mac)!!
        // 从断开态开始，避免复用 profile 时残留连接让 connect 回调立刻返回错误
        if (p.getDeviceState() != DeviceState.DISCONNECTED) {
            runCatching { p.disconnect() }
            val discDeadline = System.currentTimeMillis() + TestConfig.READY_TIMEOUT_MS
            while (System.currentTimeMillis() < discDeadline && p.getDeviceState() != DeviceState.DISCONNECTED) {
                Thread.sleep(100)
            }
        }
        try {
            val connectLatch = CountDownLatch(1)
            p.connect { code, msg ->
                CerelaxTestSupport.log("connect 回调 code=$code msg=$msg")
                connectLatch.countDown()
            }
            assertTrue(
                "connect 回调应在超时内触发",
                connectLatch.await(TestConfig.READY_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            )
            val readyDeadline = System.currentTimeMillis() + TestConfig.READY_TIMEOUT_MS
            while (System.currentTimeMillis() < readyDeadline && !p.isReady()) {
                Thread.sleep(100)
            }
            assertTrue("connect 后应 Ready", p.isReady())

            val initLatch = CountDownLatch(1)
            p.init(TestConfig.PACKAGE_SAMPLE_COUNT, TestConfig.POWER_REFRESH_INTERVAL_MS) { code, msg ->
                CerelaxTestSupport.log("init 回调 code=$code msg=$msg")
                initLatch.countDown()
            }
            assertTrue(
                "init 回调应在超时内触发",
                initLatch.await(TestConfig.INIT_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            )

            val battLatch = CountDownLatch(1)
            p.getBatteryLevel { power, msg ->
                CerelaxTestSupport.log("电量回调 power=$power msg=$msg")
                battLatch.countDown()
            }
            assertTrue("getBatteryLevel 回调应在超时内触发", battLatch.await(15_000, TimeUnit.MILLISECONDS))

            // setParam 回调重载：设回当前值，只验证回调触发、不改变设备状态。
            // getParam("NTF") 会列出设备全量默认流（含本机不支持的项），只从 spec 支持的流里选 key。
            val ntf = p.getParam("NTF")
            val supportedKeys = CerelaxSpec.supportedStreamKeys(TestConfig.targetSpec())
                .map { CerelaxSpec.paramKey(it) }
                .toSet()
            val (key, value) = CerelaxSpec.parseSwitchList(ntf).firstOrNull { it.first in supportedKeys }
                ?: throw AssertionError("设备 getParam(NTF) 中无可切换的支持流，无法测 setParam 回调，实际=$ntf")
            val paramLatch = CountDownLatch(1)
            val paramResult = CopyOnWriteArrayList<String>()
            p.setParam(key, value) { v, errorMsg ->
                paramResult.add(if (errorMsg.isNullOrBlank()) v else errorMsg)
                paramLatch.countDown()
            }
            assertTrue(
                "setParam 回调应在超时内触发",
                paramLatch.await(TestConfig.INIT_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            )
            assertFalse(
                "setParam($key,$value) 不应报错，实际=${paramResult.first()}",
                paramResult.first().startsWith("Error")
            )

            val discLatch = CountDownLatch(1)
            p.disconnect { code, msg ->
                CerelaxTestSupport.log("disconnect 回调 code=$code msg=$msg")
                discLatch.countDown()
            }
            assertTrue(
                "disconnect 回调应在超时内触发",
                discLatch.await(TestConfig.READY_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            )
        } finally {
            runCatching { if (p.getDeviceState() != DeviceState.DISCONNECTED) p.disconnect() }
        }
    }
}
