package com.yuanshan.routeros.viewmodel

import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yuanshan.routeros.model.NetworkModel
import com.yuanshan.routeros.model.RouterOsRoutingMetrics
import com.yuanshan.routeros.model.RouterOsSystemInfo
import com.yuanshan.routeros.repository.RouterOsRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@Immutable
data class RouterOsMonitorState(
    val systemInfo: RouterOsSystemInfo = RouterOsSystemInfo(),
    val isConnected: Boolean = false,
    val errorMessage: String? = null,
    val speedHistory: Map<String, Pair<List<Long>, List<Long>>> = emptyMap(),
    val currentSpeed: Map<String, Pair<Long, Long>> = emptyMap(),
    val historyCapacity: Int = RouterOsViewModel.MIN_HISTORY_SIZE,
    val refreshIntervalMs: Long = 3_000L,
    val latencyHistory: List<Int> = emptyList(),
    val connectionHistory: List<Long> = emptyList(),
    val lastSuccessAtMs: Long? = null,
)

/**
 * RouterOS 监控 ViewModel
 */
class RouterOsViewModel : ViewModel() {

    companion object {
        private const val TAG = "RouterOsViewModel"
        private const val MIN_REFRESH_INTERVAL_MS = 100L
        private const val MAX_RETRY_INTERVAL_MS = 60_000L
        private const val ROUTING_PROBE_INTERVAL_MS = 15_000L

        /** 流量曲线覆盖的时间窗口。 */
        const val TRAFFIC_WINDOW_MS = 5 * 60_000L

        /** 延迟和连接数曲线保留的探测点数（15 秒一次，约 15 分钟）。 */
        const val PROBE_HISTORY_SIZE = 60

        const val MIN_HISTORY_SIZE = 30
        private const val MAX_HISTORY_SIZE = 600
    }

    // RouterOS数据接口
    private val repository = RouterOsRepository()

    // 每个接口的速率估算器
    private val rateEstimators = mutableMapOf<String, CounterRateEstimator>()

    private val _uiState = MutableStateFlow(RouterOsMonitorState())
    val uiState: StateFlow<RouterOsMonitorState> = _uiState.asStateFlow()

    // 由独立探测协程更新的 Ping / 连接跟踪指标
    @Volatile
    private var routingMetrics = RouterOsRoutingMetrics()

    // 自动刷新任务
    private var refreshJob: Job? = null
    private var probeJob: Job? = null
    private var refreshIntervalMs = 3000L  // 默认 3 秒刷新一次
    private var connectionConfig: ConnectionConfig? = null
    private var configuredPingTarget = RouterOsRepository.DEFAULT_PING_TARGET

    private data class ConnectionConfig(
        val host: String,
        val port: Int,
        val username: String,
        val password: String,
    )

    /**
     * 配置连接信息
     */
    fun configure(
        host: String,
        port: Int = 8728,
        username: String = "admin",
        password: String = "",
        pingTarget: String = "223.5.5.5",
        refreshIntervalMs: Long = 3000L
    ) {
        val newConnectionConfig = ConnectionConfig(host, port, username, password)
        val safeRefreshInterval = refreshIntervalMs.coerceAtLeast(MIN_REFRESH_INTERVAL_MS)
        val connectionChanged = connectionConfig != newConnectionConfig
        val pingTargetChanged = configuredPingTarget != pingTarget
        val refreshIntervalChanged = this.refreshIntervalMs != safeRefreshInterval

        if (connectionChanged) {
            stopAutoRefresh()
            resetCollectedData()
            repository.configure(host, port, username, password, pingTarget)
            connectionConfig = newConnectionConfig
            configuredPingTarget = pingTarget
            startDataRefresh(safeRefreshInterval)
            startRoutingProbe()
            return
        }

        if (pingTargetChanged) {
            configuredPingTarget = pingTarget
            repository.updatePingTarget(pingTarget)
            routingMetrics = RouterOsRoutingMetrics()
            _uiState.update { it.copy(latencyHistory = emptyList()) }
        }

        if (refreshIntervalChanged) {
            updateRefreshInterval(safeRefreshInterval)
        } else if (refreshJob?.isActive != true) {
            startDataRefresh(safeRefreshInterval)
        }
        if (probeJob?.isActive != true) startRoutingProbe()
    }

    private fun resetCollectedData() {
        routingMetrics = RouterOsRoutingMetrics()
        // 连接切换后的计数器不属于同一采样序列，必须重新建立基线。
        rateEstimators.clear()
        _uiState.update {
            it.copy(
                latencyHistory = emptyList(),
                connectionHistory = emptyList(),
                speedHistory = emptyMap(),
                currentSpeed = emptyMap(),
            )
        }
    }

    /**
     * 刷新一次数据。由唯一的自动刷新协程串行调用，避免慢网络下任务重叠。
     */
    private suspend fun refreshOnce(): Boolean {
        val result = repository.getSystemInfo(routingMetrics)
        result.fold(
            onSuccess = { info ->
                val now = SystemClock.elapsedRealtime()
                _uiState.update { prev ->
                    val (nextHistory, nextSpeed) = computeSpeedHistory(
                        networks = info.networks,
                        previousHistory = prev.speedHistory,
                        maxHistorySize = prev.historyCapacity,
                        nowMs = now,
                    )
                    prev.copy(
                        systemInfo = info,
                        isConnected = true,
                        errorMessage = null,
                        lastSuccessAtMs = now,
                        speedHistory = nextHistory,
                        currentSpeed = nextSpeed,
                    )
                }
            },
            onFailure = { error ->
                _uiState.update { prev ->
                    prev.copy(
                        isConnected = false,
                        errorMessage = error.message
                            ?: "无法连接到 RouterOS 设备，请检查网络和连接配置",
                    )
                }
                Log.w(TAG, "数据刷新失败，稍后重试: ${error.message}")
                repository.resetMainConnection()
            }
        )

        return result.isSuccess
    }

    /**
     * 计算网速和历史曲线。速率由滑动窗口估算，首个样本不计入历史。
     */
    private fun computeSpeedHistory(
        networks: List<NetworkModel>,
        previousHistory: Map<String, Pair<List<Long>, List<Long>>>,
        maxHistorySize: Int,
        nowMs: Long,
    ): Pair<Map<String, Pair<List<Long>, List<Long>>>, Map<String, Pair<Long, Long>>> {
        val currentHistory = previousHistory.toMutableMap()
        val currentSpeeds = mutableMapOf<String, Pair<Long, Long>>()
        val activeInterfaces = networks.mapTo(mutableSetOf()) { it.interfaceName }

        // 接口被删除或改名时及时释放对应历史，避免 Map 长期增长。
        currentHistory.keys.retainAll(activeInterfaces)
        rateEstimators.keys.retainAll(activeInterfaces)

        networks.forEach { network ->
            val name = network.interfaceName
            val estimator = rateEstimators.getOrPut(name) { CounterRateEstimator() }
            val rate = estimator.add(nowMs, network.rxBytes, network.txBytes) ?: return@forEach
            val (rxHistory, txHistory) = currentHistory[name] ?: (emptyList<Long>() to emptyList())
            currentHistory[name] =
                (rxHistory + rate.first).takeLast(maxHistorySize) to
                    (txHistory + rate.second).takeLast(maxHistorySize)
            currentSpeeds[name] = rate
        }

        return currentHistory to currentSpeeds
    }

    private fun startDataRefresh(intervalMs: Long) {
        refreshJob?.cancel()
        updateRefreshInterval(intervalMs)

        refreshJob = viewModelScope.launch {
            var consecutiveFailures = 0
            while (isActive) {
                val success = refreshOnce()
                consecutiveFailures = if (success) 0 else (consecutiveFailures + 1).coerceAtMost(3)

                val retryMultiplier = 1L shl consecutiveFailures
                val nextDelay = if (success) {
                    refreshIntervalMs
                } else {
                    (refreshIntervalMs * retryMultiplier).coerceAtMost(MAX_RETRY_INTERVAL_MS)
                }
                delay(nextDelay)
            }
        }
        Log.i(TAG, "自动刷新已启动，间隔: ${refreshIntervalMs}ms")
    }

    private fun updateRefreshInterval(intervalMs: Long) {
        refreshIntervalMs = intervalMs.coerceAtLeast(MIN_REFRESH_INTERVAL_MS)
        val capacity = (TRAFFIC_WINDOW_MS / refreshIntervalMs).toInt()
            .coerceIn(MIN_HISTORY_SIZE, MAX_HISTORY_SIZE)
        _uiState.update {
            it.copy(
                refreshIntervalMs = refreshIntervalMs,
                historyCapacity = capacity,
            )
        }
    }

    /**
     * Ping 和连接跟踪走独立连接、独立协程，避免约 1 秒的探测阻塞主刷新。
     */
    private fun startRoutingProbe() {
        probeJob?.cancel()
        probeJob = viewModelScope.launch {
            while (isActive) {
                val metrics = repository.probeRoutingMetrics()
                routingMetrics = metrics
                _uiState.update { prev ->
                    prev.copy(
                        systemInfo = prev.systemInfo.copy(routingMetrics = metrics),
                        latencyHistory = metrics.latencyMs?.let {
                            (prev.latencyHistory + it).takeLast(PROBE_HISTORY_SIZE)
                        } ?: prev.latencyHistory,
                        connectionHistory = metrics.activeConnections?.let {
                            (prev.connectionHistory + it).takeLast(PROBE_HISTORY_SIZE)
                        } ?: prev.connectionHistory,
                    )
                }
                delay(ROUTING_PROBE_INTERVAL_MS)
            }
        }
    }

    /**
     * 停止自动刷新
     */
    fun stopAutoRefresh() {
        refreshJob?.cancel()
        refreshJob = null
        probeJob?.cancel()
        probeJob = null
    }

    fun stopMonitoring() {
        stopAutoRefresh()
        repository.closeConnection()
        _uiState.update { it.copy(isConnected = false) }
    }


    /**
     * 释放资源
     */
    override fun onCleared() {
        stopMonitoring()
        super.onCleared()
    }

    /**
     * 清除错误信息
     */
    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }
}
