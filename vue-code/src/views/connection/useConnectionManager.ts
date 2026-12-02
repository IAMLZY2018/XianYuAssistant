import { ref, onMounted, onUnmounted } from 'vue'
import { showConfirm } from '@/utils/confirm'
import { getAccountList } from '@/api/account'
import {
  getBatchConnectionStatus,
  getStartupStatus,
  startAllConnections,
  stopAllConnections,
  type BatchConnectionStatus,
  type StartupStatus
} from '@/api/websocket'
import { showSuccess, showError, showInfo } from '@/utils'
import type { Account } from '@/types'

interface LogEntry {
  time: string
  message: string
  isError?: boolean
}

export function useConnectionManager() {
  const loading = ref(false)
  const bulkLoading = ref(false)
  const accounts = ref<Account[]>([])
  const selectedAccountId = ref<number | null>(null)
  const startupStatus = ref<StartupStatus | null>(null)
  const logs = ref<LogEntry[]>([])
  let statusInterval: number | null = null
  let startupInterval: number | null = null
  let batchRequestSeq = 0
  let startupPollInFlight = false

  // 列表仅使用批量接口的安全状态字段，不保留 Cookie/Token 明文。
  const allConnectionStatuses = ref<Map<number, BatchConnectionStatus>>(new Map())

  const dialogs = ref({
    detail: false,
    manualCookie: false,
    manualToken: false,
    qrUpdate: false
  })

  const loadAccounts = async () => {
    loading.value = true
    try {
      const response = await getAccountList()
      if (response.code === 0 || response.code === 200) {
        accounts.value = response.data?.accounts || []
        if (selectedAccountId.value && !accounts.value.some(account => Number(account.id) === selectedAccountId.value)) {
          selectedAccountId.value = null
        }
        await loadAllConnectionStatuses()
      } else {
        throw new Error(response.msg || '获取账号列表失败')
      }
    } catch (error: any) {
      if (!error.messageShown) showError('加载账号列表失败: ' + error.message)
      accounts.value = []
      allConnectionStatuses.value = new Map()
    } finally {
      loading.value = false
    }
  }

  const loadAllConnectionStatuses = async () => {
    const requestSeq = ++batchRequestSeq
    try {
      const response = await getBatchConnectionStatus()
      if (requestSeq !== batchRequestSeq) return
      if (response.code !== 0 && response.code !== 200) {
        throw new Error(response.msg || '获取账号连接状态失败')
      }
      const next = new Map<number, BatchConnectionStatus>()
      for (const status of response.data || []) {
        next.set(Number(status.xianyuAccountId), status)
      }
      allConnectionStatuses.value = next
    } catch (error: any) {
      if (requestSeq === batchRequestSeq && !error.messageShown) {
        addLog('加载账号状态失败: ' + error.message, true)
      }
    }
  }

  const selectAccount = (accountId: number) => {
    selectedAccountId.value = accountId
  }

  const startAutoRefresh = () => {
    stopAutoRefresh()
    statusInterval = window.setInterval(() => {
      void loadAllConnectionStatuses()
    }, 10000)
  }

  const stopAutoRefresh = () => {
    if (statusInterval !== null) {
      clearInterval(statusInterval)
      statusInterval = null
    }
  }

  const stopStartupPolling = () => {
    if (startupInterval !== null) {
      clearInterval(startupInterval)
      startupInterval = null
    }
  }

  const refreshStartupStatus = async () => {
    if (startupPollInFlight) return
    startupPollInFlight = true
    try {
      const response = await getStartupStatus()
      if (response.code === 0 || response.code === 200) {
        startupStatus.value = response.data || null
        if (startupStatus.value?.status === 'starting') {
          void loadAllConnectionStatuses()
        } else {
          stopStartupPolling()
          void loadAllConnectionStatuses()
        }
      }
    } catch (error: any) {
      if (!error.messageShown) addLog('读取启动进度失败: ' + error.message, true)
    } finally {
      startupPollInFlight = false
    }
  }

  const startStartupPolling = () => {
    stopStartupPolling()
    void refreshStartupStatus()
    startupInterval = window.setInterval(() => void refreshStartupStatus(), 2000)
  }

  const handleStartAllConnections = async () => {
    bulkLoading.value = true
    try {
      const response = await startAllConnections()
      if (response.code !== 0 && response.code !== 200) {
        throw new Error(response.msg || '提交全部账号错峰启动失败')
      }
      startupStatus.value = response.data || null
      showSuccess(response.msg || '已提交全部账号错峰启动')
      if (startupStatus.value?.status === 'starting') startStartupPolling()
      else await loadAllConnectionStatuses()
    } catch (error: any) {
      if (!error.messageShown) showError('全部启动失败: ' + error.message)
    } finally {
      bulkLoading.value = false
    }
  }

  const handleStopAllConnections = async () => {
    try {
      await showConfirm('停止后将无法接收任何账号的新消息，确定要全部断开吗？', '确认全部断开')
    } catch {
      return
    }
    bulkLoading.value = true
    try {
      const response = await stopAllConnections()
      if (response.code !== 0 && response.code !== 200) {
        throw new Error(response.msg || '停止全部连接失败')
      }
      stopStartupPolling()
      if (startupStatus.value) {
        startupStatus.value = { ...startupStatus.value, status: 'cancelled', message: '已停止全部账号连接' }
      }
      showSuccess(response.msg || '已断开全部连接')
      await loadAllConnectionStatuses()
    } catch (error: any) {
      if (!error.messageShown) showError('全部断开失败: ' + error.message)
    } finally {
      bulkLoading.value = false
    }
  }

  const handleRefresh = async () => {
    await loadAllConnectionStatuses()
    showInfo('状态已刷新')
  }

  const addLog = (message: string, isError = false) => {
    const time = new Date().toLocaleTimeString()
    logs.value.push({ time, message, isError })
    if (logs.value.length > 50) logs.value.shift()
  }

  const getAccountName = (account: Account) => account.accountNote || account.unb || '未命名账号'
  const getAccountAvatar = (account: Account) => getAccountName(account).charAt(0)

  const getCookieStatusText = (status?: number | null) => {
    if (status === undefined || status === null) return '未知'
    const map: Record<number, string> = { 1: '有效', 2: '过期', 3: '失效' }
    return map[status] || '未知'
  }

  const getCookieStatusType = (status?: number | null) => {
    if (status === undefined || status === null) return 'neutral'
    const map: Record<number, string> = { 1: 'success', 2: 'warning', 3: 'danger' }
    return map[status] || 'neutral'
  }

  const formatTimestamp = (timestamp?: number) => {
    if (!timestamp) return '未设置'
    return new Date(timestamp).toLocaleString('zh-CN', {
      year: 'numeric', month: '2-digit', day: '2-digit',
      hour: '2-digit', minute: '2-digit', second: '2-digit'
    })
  }

  const isTokenExpired = (timestamp?: number) => !!timestamp && Date.now() > timestamp
  const getTokenStatusText = (timestamp?: number) => !timestamp ? '未设置' : isTokenExpired(timestamp) ? '已过期' : '有效'
  const getTokenStatusType = (timestamp?: number) => !timestamp ? 'neutral' : isTokenExpired(timestamp) ? 'danger' : 'success'

  onMounted(async () => {
    await loadAccounts()
    await refreshStartupStatus()
    if (startupStatus.value?.status === 'starting') startStartupPolling()
    startAutoRefresh()
  })

  onUnmounted(() => {
    stopAutoRefresh()
    stopStartupPolling()
  })

  return {
    loading,
    bulkLoading,
    accounts,
    selectedAccountId,
    startupStatus,
    logs,
    dialogs,
    allConnectionStatuses,
    loadAccounts,
    loadAllConnectionStatuses,
    selectAccount,
    handleStartAllConnections,
    handleStopAllConnections,
    handleRefresh,
    getAccountName,
    getAccountAvatar,
    getCookieStatusText,
    getCookieStatusType,
    formatTimestamp,
    addLog
  }
}
