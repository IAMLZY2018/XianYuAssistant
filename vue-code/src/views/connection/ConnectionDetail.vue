<script setup lang="ts">
import { ref, watch, computed, onMounted, onUnmounted, onBeforeUnmount } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  clearAccountRisk,
  getBatchConnectionStatus,
  getConnectionStatus,
  startConnection,
  stopConnection,
  type BatchConnectionStatus
} from '@/api/websocket'
import { queryOperationLogs, type OperationLog } from '@/api/operation-log'
import { getAccountList } from '@/api/account'
import { showSuccess, showError, showInfo } from '@/utils'
import { showConfirm } from '@/utils/confirm'
import { toast } from '@/utils/toast'
import DesktopDetail from './components/ConnectionDetail.vue'
import ManualUpdateCookieModal from './components/ManualUpdateCookieModal.vue'
import QRUpdateDialog from './components/QRUpdateDialog.vue'
import CaptchaGuideDialog from './components/CaptchaGuideDialog.vue'

import IconCookie from '@/components/icons/IconCookie.vue'
import IconKey from '@/components/icons/IconKey.vue'
import IconPlay from '@/components/icons/IconPlay.vue'
import IconStop from '@/components/icons/IconStop.vue'
import IconQrCode from '@/components/icons/IconQrCode.vue'
import IconRefresh from '@/components/icons/IconRefresh.vue'
import IconLog from '@/components/icons/IconLog.vue'
import IconCheck from '@/components/icons/IconCheck.vue'
import IconAlert from '@/components/icons/IconAlert.vue'
import IconChevronLeft from '@/components/icons/IconChevronLeft.vue'
import IconHelp from '@/components/icons/IconHelp.vue'
import IconCopy from '@/components/icons/IconCopy.vue'

interface ConnectionStatus {
  xianyuAccountId: number
  connected: boolean
  status: string
  cookieStatus?: number | null
  cookieText?: string
  mH5Tk?: string
  mh5Tk?: string
  websocketToken?: string
  tokenExpireTime?: number
  autoDeliveryOn?: boolean
  autoReplyOn?: boolean
}

const route = useRoute()
const router = useRouter()
const accountId = computed(() => Number(route.params.id) || null)

const accountName = ref('')
const loadAccountName = async () => {
  if (!accountId.value) return
  try {
    const res = await getAccountList()
    if (res.code === 200 && res.data) {
      const acc = (res.data.accounts || res.data || []).find((a: any) => a.id === accountId.value)
      accountName.value = acc?.accountNote || acc?.unb || ''
    }
  } catch (e) {
    accountName.value = ''
  }
}

const isMobile = ref(false)
const checkScreenSize = () => { isMobile.value = window.innerWidth < 768 }
onMounted(() => {
  checkScreenSize()
  window.addEventListener('resize', checkScreenSize)
})
onUnmounted(() => { window.removeEventListener('resize', checkScreenSize) })

const credentialDetails = ref<ConnectionStatus | null>(null)
const riskStatus = ref<BatchConnectionStatus | null>(null)
const statusLoading = ref(false)
const operationLogs = ref<OperationLog[]>([])
let statusInterval: number | null = null
let credentialRequestSeq = 0

const connectionStatus = computed<ConnectionStatus | null>(() => {
  const summary = riskStatus.value
  const details = credentialDetails.value
  if (!summary && !details) return null
  return {
    xianyuAccountId: accountId.value || details?.xianyuAccountId || 0,
    connected: summary?.connected ?? details?.connected ?? false,
    status: details?.status || (summary?.connected ? '已连接' : '未连接'),
    cookieStatus: summary?.cookieStatus ?? details?.cookieStatus,
    cookieText: details?.cookieText,
    mH5Tk: details?.mH5Tk,
    mh5Tk: details?.mh5Tk,
    websocketToken: details?.websocketToken,
    tokenExpireTime: summary?.tokenExpireTime ?? details?.tokenExpireTime,
    autoDeliveryOn: summary?.autoDeliveryOn ?? details?.autoDeliveryOn,
    autoReplyOn: summary?.autoReplyOn ?? details?.autoReplyOn
  }
})

const showManualUpdateCookieDialog = ref(false)
const showQRUpdateDialog = ref(false)
const showCaptchaGuideDialog = ref(false)
const showCredentialSection = ref(false)

const loadConnectionStatus = async (silent = false) => {
  const requestedAccountId = accountId.value
  if (!requestedAccountId) return
  const requestSeq = ++credentialRequestSeq
  if (!silent) statusLoading.value = true
  try {
    const response = await getConnectionStatus(requestedAccountId)
    if (requestSeq !== credentialRequestSeq || accountId.value !== requestedAccountId) return
    if (response.code === 0 || response.code === 200) {
      credentialDetails.value = response.data as ConnectionStatus
    } else {
      throw new Error(response.msg || '获取连接状态失败')
    }
  } catch (error: any) {
    console.error('加载状态失败:', error.message)
  } finally {
    if (requestSeq === credentialRequestSeq) statusLoading.value = false
  }
}

const loadRiskStatus = async () => {
  const requestedAccountId = accountId.value
  if (!requestedAccountId) return
  try {
    const response = await getBatchConnectionStatus()
    if (accountId.value !== requestedAccountId) return
    if (response.code === 0 || response.code === 200) {
      riskStatus.value = (response.data || []).find(
        item => Number(item.xianyuAccountId) === requestedAccountId
      ) || null
    }
  } catch (error: any) {
    console.error('加载风控状态失败:', error.message)
  }
}

const loadOperationLogs = async () => {
  if (!accountId.value) return
  try {
    const response = await queryOperationLogs({
      accountId: accountId.value,
      page: 1,
      pageSize: 20
    })
    if (response.code === 0 || response.code === 200) {
      const data = response.data
      operationLogs.value = (data?.logs || []).filter(
        (log: OperationLog) => log.operationModule === 'COOKIE' || log.operationModule === 'TOKEN'
      )
    }
  } catch (error: any) {
    console.error('加载操作日志失败:', error.message)
  }
}

const handleStartConnection = async () => {
  if (!accountId.value) return
  statusLoading.value = true
  try {
    const response = await startConnection(accountId.value)
    if (response.code === 0 || response.code === 200) {
      await loadRiskStatus()
      if (showCredentialSection.value) await loadConnectionStatus()
      toast.info('1、请勿使用闲鱼网页版进行消息回复，不然容易触发风控；2、刚开始使用会掉线且无法自动刷新的情况，属于正常，多挂几天就好了；3、有问题可以在"系统设置"->"关于"加入交流群；')
    } else if (response.code === 1001 && response.data?.needCaptcha) {
      showCaptchaGuideDialog.value = true
    } else {
      throw new Error(response.msg || '启动连接失败')
    }
  } catch (error: any) {
    if (error !== 'cancel' && error !== 'close') {
      showError('启动连接失败: ' + error.message)
    }
  } finally {
    statusLoading.value = false
  }
}

const handleStopConnection = async () => {
  if (!accountId.value) return
  if (!confirm('断开连接后将无法接收消息和执行自动化流程，确定要断开连接吗？')) return

  statusLoading.value = true
  try {
    const response = await stopConnection(accountId.value)
    if (response.code === 0 || response.code === 200) {
      showSuccess('连接已断开')
      await loadRiskStatus()
      if (showCredentialSection.value) await loadConnectionStatus()
    } else {
      throw new Error(response.msg || '断开连接失败')
    }
  } catch (error: any) {
    showError('断开连接失败: ' + error.message)
  } finally {
    statusLoading.value = false
  }
}

const handleRefresh = async () => {
  await Promise.all([
    loadRiskStatus(),
    loadOperationLogs(),
    showCredentialSection.value ? loadConnectionStatus() : Promise.resolve()
  ])
  showInfo('状态已刷新')
}

const handleManualUpdateCookieSuccess = async () => {
  await loadRiskStatus()
  if (showCredentialSection.value) await loadConnectionStatus()
}

const handleQRUpdateSuccess = async () => {
  await loadRiskStatus()
  if (showCredentialSection.value) await loadConnectionStatus()
}

const handleClearRisk = async () => {
  if (!accountId.value) return
  try {
    await showConfirm('解除风控后该账号会恢复自动化操作，确定继续吗？', '确认解除风控')
  } catch {
    return
  }
  try {
    const response = await clearAccountRisk(accountId.value, '管理员手动解除风控')
    if (response.code !== 0 && response.code !== 200) {
      throw new Error(response.msg || '解除风控失败')
    }
    if (response.data === false) throw new Error('风控状态未能解除')
    showSuccess('风控状态已解除')
    await loadRiskStatus()
  } catch (error: any) {
    showError('解除风控失败: ' + error.message)
  }
}

const handleCaptchaConfirm = () => {
  window.open('https://www.goofish.com/im', '_blank')
  showInfo('请完成验证后使用帮助按钮获取凭证')
}

const handleBack = () => {
  router.push('/connection')
}

const getCookieStatusText = (status?: number | null) => {
  if (status === undefined || status === null) return '未知'
  const map: Record<number, string> = { 1: '有效', 2: '过期', 3: '失效' }
  return map[status] || '未知'
}

const getCookieStatusColor = (status?: number | null) => {
  if (status === 1) return '#30D158'
  if (status === 2) return '#FF9F0A'
  if (status === 3) return '#FF453A'
  return 'rgba(28,28,30,.55)'
}

const formatTimestamp = (timestamp?: number | string) => {
  if (!timestamp) return '未设置'
  const date = new Date(timestamp)
  return date.toLocaleString('zh-CN', {
    year: 'numeric', month: '2-digit', day: '2-digit',
    hour: '2-digit', minute: '2-digit', second: '2-digit'
  }).replace(/\//g, '-')
}

const isTokenExpired = (timestamp?: number) => {
  if (!timestamp) return false
  return Date.now() > timestamp
}

const getTokenStatusText = (timestamp?: number) => {
  if (!timestamp) return '未设置'
  return isTokenExpired(timestamp) ? '已过期' : '有效'
}

const getTokenStatusColor = (timestamp?: number) => {
  if (!timestamp) return 'rgba(28,28,30,.55)'
  return isTokenExpired(timestamp) ? '#FF453A' : '#30D158'
}

const h5Token = computed(() => connectionStatus.value?.mH5Tk || connectionStatus.value?.mh5Tk)

const getMH5TkStatusText = (mH5Tk?: string) => {
  if (!mH5Tk) return '未设置'
  return '有效'
}

const getMH5TkStatusColor = (mH5Tk?: string) => {
  if (!mH5Tk) return 'rgba(28,28,30,.55)'
  return '#30D158'
}

const getOperationStatusText = (status: number) => {
  const map: Record<number, string> = { 1: '成功', 2: '失败', 3: '部分成功' }
  return map[status] || '未知'
}

const getOperationStatusColor = (status: number) => {
  if (status === 1) return '#30D158'
  if (status === 2) return '#FF453A'
  if (status === 3) return '#FF9F0A'
  return 'rgba(28,28,30,.55)'
}

const canSyncGoods = computed(() => connectionStatus.value?.cookieStatus === 1)
const canAutoReply = computed(() => connectionStatus.value?.connected === true)

const copyToClipboard = (text: string) => {
  navigator.clipboard.writeText(text).then(() => {
    showSuccess('已复制到剪贴板')
  }).catch(() => {
    showError('复制失败')
  })
}

watch(accountId, (newId) => {
  credentialRequestSeq++
  credentialDetails.value = null
  riskStatus.value = null
  operationLogs.value = []
  if (newId) {
    loadAccountName()
    loadRiskStatus()
    loadOperationLogs()
    if (showCredentialSection.value) loadConnectionStatus()
    if (statusInterval) clearInterval(statusInterval)
    statusInterval = window.setInterval(() => {
      if (accountId.value) {
        loadRiskStatus()
        loadOperationLogs()
      }
    }, 10000)
  } else {
    credentialRequestSeq++
    credentialDetails.value = null
    riskStatus.value = null
    operationLogs.value = []
    if (statusInterval) {
      clearInterval(statusInterval)
      statusInterval = null
    }
  }
}, { immediate: true })

watch(showCredentialSection, (opened) => {
  if (opened) {
    void loadConnectionStatus()
  } else {
    credentialRequestSeq++
    statusLoading.value = false
    credentialDetails.value = null
  }
})

onBeforeUnmount(() => {
  if (statusInterval) clearInterval(statusInterval)
})
</script>

<template>
  <!-- Desktop: reuse desktop component -->
  <DesktopDetail v-if="!isMobile" :account-id="accountId" />

  <!-- Mobile: custom native-style page -->
  <div v-else class="page">
    <header class="page__header">
      <button class="page__back" @click="handleBack">
        <IconChevronLeft />
        <span>返回</span>
      </button>
      <h1 class="page__title">连接详情</h1>
      <button class="page__action" @click="handleRefresh" :disabled="statusLoading">
        <IconRefresh />
      </button>
    </header>

    <div class="page__scroll" :class="{ 'page__scroll--loading': statusLoading }">
      <div v-if="connectionStatus" class="page__body">
        <div v-if="accountName" class="page__account-name">{{ accountName }}</div>
        <div v-if="riskStatus?.riskLevel === 'RISK_BLOCKED'" class="page-risk-alert" role="alert">
          <div class="page-risk-alert__copy">
            <strong>账号已被风控拦截</strong>
            <span>{{ riskStatus.riskReason || '系统检测到异常操作，自动化任务已暂停。' }}</span>
          </div>
          <button class="page-risk-alert__action" :disabled="statusLoading" @click="handleClearRisk">解除风控</button>
        </div>
        <div v-else-if="riskStatus?.riskLevel === 'COOLDOWN'" class="page-risk-alert page-risk-alert--cooldown" role="status">
          <div class="page-risk-alert__copy">
            <strong>账号处于风控冷却中</strong>
            <span>{{ riskStatus.riskReason || '部分自动化操作暂时受限。' }}</span>
          </div>
        </div>
        <div class="cap-section">
          <div class="cap-card" :class="canSyncGoods ? 'cap-card--ok' : 'cap-card--err'">
            <div class="cap-card__dot"></div>
            <div class="cap-card__text">
              <span class="cap-card__label">Cookie 状态</span>
              <span class="cap-card__desc">{{ canSyncGoods ? '有效' : '无效' }}</span>
            </div>
            <button class="act-btn act-btn--outline act-btn--card" @click="showCredentialSection = !showCredentialSection">
              <IconKey /><span>{{ showCredentialSection ? '收起' : '凭证' }}</span>
            </button>
          </div>
          <div class="cap-card" :class="canAutoReply ? 'cap-card--ok' : 'cap-card--err'">
            <div class="cap-card__dot"></div>
            <div class="cap-card__text">
              <span class="cap-card__label">Websocket 状态</span>
              <span class="cap-card__desc">{{ canAutoReply ? '已连接' : '未连接' }}</span>
            </div>
            <button
              v-if="connectionStatus.connected === true"
              class="act-btn act-btn--danger act-btn--card"
              @click="handleStopConnection"
            >
              <IconStop /><span>断开</span>
            </button>
            <button
              v-else
              class="act-btn act-btn--success act-btn--card"
              @click="handleStartConnection"
            >
              <IconPlay /><span>连接</span>
            </button>
          </div>
          <div class="cap-card" :class="connectionStatus.autoDeliveryOn ? 'cap-card--ok' : 'cap-card--err'">
            <div class="cap-card__dot"></div>
            <div class="cap-card__text">
              <span class="cap-card__label">自动发货</span>
              <span class="cap-card__desc">{{ connectionStatus.autoDeliveryOn ? (connectionStatus.connected ? 'WS 发货' : '凭证发货') : '未开启' }}</span>
            </div>
          </div>
          <div class="cap-card" :class="connectionStatus.autoReplyOn ? 'cap-card--ok' : 'cap-card--err'">
            <div class="cap-card__dot"></div>
            <div class="cap-card__text">
              <span class="cap-card__label">自动回复</span>
              <span class="cap-card__desc">{{ connectionStatus.autoReplyOn ? '已开启' : '未开启' }}</span>
            </div>
          </div>
        </div>

        <div class="action-row action-row--sub">
          <button class="act-btn act-btn--outline" @click="showQRUpdateDialog = true">
            <IconQrCode /><span>扫码更新</span>
          </button>
        </div>

        <Transition name="slide">
          <div v-if="showCredentialSection" class="cred-section">
            <div class="cred-block">
              <div class="cred-block__head">
                <div class="cred-block__left">
                  <div class="cred-block__icon cred-block__icon--cookie"><IconCookie /></div>
                  <span class="cred-block__name">Cookie</span>
                </div>
                <span class="cred-block__status" :style="{ color: getCookieStatusColor(connectionStatus.cookieStatus) }">
                  {{ getCookieStatusText(connectionStatus.cookieStatus) }}
                </span>
              </div>
              <div class="cred-block__body" v-if="connectionStatus.cookieText">
                <div class="cred-block__code">{{ connectionStatus.cookieText }}</div>
                <div class="cred-block__meta">
                  <span>{{ connectionStatus.cookieText.length }} 字符</span>
                  <button class="cred-block__copy" @click="copyToClipboard(connectionStatus.cookieText)">
                    <IconCopy />
                  </button>
                </div>
              </div>
              <div class="cred-block__empty" v-else>未设置</div>
              <div class="cred-block__foot">
                <button class="act-btn act-btn--tiny" @click="showManualUpdateCookieDialog = true">
                  <span>手动更新</span>
                </button>
              </div>
            </div>

            <div class="cred-block">
              <div class="cred-block__head">
                <div class="cred-block__left">
                  <div class="cred-block__icon cred-block__icon--token"><IconKey /></div>
                  <span class="cred-block__name">WebSocket Token</span>
                </div>
                <span class="cred-block__status" :style="{ color: getTokenStatusColor(connectionStatus.tokenExpireTime) }">
                  {{ getTokenStatusText(connectionStatus.tokenExpireTime) }}
                </span>
              </div>
              <div class="cred-block__body" v-if="connectionStatus.websocketToken">
                <div class="cred-block__code">{{ connectionStatus.websocketToken }}</div>
                <div class="cred-block__meta">
                  <span>{{ connectionStatus.websocketToken.length }} 字符</span>
                  <button class="cred-block__copy" @click="copyToClipboard(connectionStatus.websocketToken)">
                    <IconCopy />
                  </button>
                </div>
              </div>
              <div class="cred-block__empty" v-else>未设置</div>
              <div class="cred-block__foot" v-if="connectionStatus.tokenExpireTime">
                <span class="cred-block__expire">过期时间: {{ formatTimestamp(connectionStatus.tokenExpireTime) }}</span>
              </div>
            </div>

            <div class="cred-block" v-if="h5Token">
              <div class="cred-block__head">
                <div class="cred-block__left">
                  <div class="cred-block__icon cred-block__icon--h5"><IconHelp /></div>
                  <span class="cred-block__name">H5 Token</span>
                </div>
                <span class="cred-block__status" :style="{ color: getMH5TkStatusColor(h5Token) }">
                  {{ getMH5TkStatusText(h5Token) }}
                </span>
              </div>
              <div class="cred-block__body">
                <div class="cred-block__code">{{ h5Token }}</div>
                <div class="cred-block__meta">
                  <span>{{ h5Token.length }} 字符</span>
                  <button class="cred-block__copy" @click="copyToClipboard(h5Token)">
                    <IconCopy />
                  </button>
                </div>
              </div>
            </div>
          </div>
        </Transition>

        <div class="log-section">
          <div class="log-section__header">
            <div class="log-section__title"><IconLog /><span>操作日志</span></div>
          </div>
          <div class="log-container">
            <div v-for="log in operationLogs" :key="log.id" class="log-entry">
              <span class="log-entry__time">{{ formatTimestamp(log.createTime) }}</span>
              <span class="log-entry__desc">{{ log.operationDesc }}</span>
              <span class="log-entry__status" :style="{ color: getOperationStatusColor(log.operationStatus) }">
                {{ getOperationStatusText(log.operationStatus) }}
              </span>
            </div>
            <div v-if="operationLogs.length === 0" class="log-empty">暂无日志</div>
          </div>
        </div>
      </div>

      <div v-else-if="!statusLoading" class="page__empty">
        <p>加载中...</p>
      </div>
    </div>

    <ManualUpdateCookieModal
      v-if="connectionStatus"
      v-model="showManualUpdateCookieDialog"
      :account-id="accountId || 0"
      :current-cookie="connectionStatus.cookieText || ''"
      @success="handleManualUpdateCookieSuccess"
    />
    <QRUpdateDialog
      v-model="showQRUpdateDialog"
      :account-id="accountId || 0"
      @success="handleQRUpdateSuccess"
    />
    <CaptchaGuideDialog
      v-model="showCaptchaGuideDialog"
      @confirm="handleCaptchaConfirm"
    />
  </div>
</template>

<style scoped>
.page {
  height: 100%;
  display: flex;
  flex-direction: column;
  background: #f5f5f7;
  overflow: hidden;
}

.page__header {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 12px 16px;
  background: rgba(255, 255, 255, 0.82);
  backdrop-filter: blur(20px);
  -webkit-backdrop-filter: blur(20px);
  border-bottom: 1px solid rgba(0, 0, 0, 0.06);
  flex-shrink: 0;
  position: sticky;
  top: 0;
  z-index: 10;
}

.page__back {
  display: flex;
  align-items: center;
  gap: 4px;
  font-size: 16px;
  font-weight: 500;
  color: #0A84FF;
  cursor: pointer;
  background: none;
  border: none;
  padding: 4px 0;
  -webkit-tap-highlight-color: transparent;
}

.page__back svg { width: 22px; height: 22px; }

.page__title {
  flex: 1;
  font-size: 17px;
  font-weight: 600;
  color: #1c1c1e;
  margin: 0;
  letter-spacing: -0.01em;
}

.page__action {
  width: 36px;
  height: 36px;
  display: flex;
  align-items: center;
  justify-content: center;
  background: rgba(0, 0, 0, 0.05);
  border: none;
  border-radius: 10px;
  color: #0A84FF;
  cursor: pointer;
  -webkit-tap-highlight-color: transparent;
}

.page__action:disabled { opacity: 0.4; }
.page__action svg { width: 18px; height: 18px; }

.page__scroll {
  flex: 1;
  overflow-y: auto;
  -webkit-overflow-scrolling: touch;
  scrollbar-width: none;
}

.page__scroll::-webkit-scrollbar { display: none; }
.page__scroll--loading { opacity: 0.5; pointer-events: none; }

.page__body {
  display: flex;
  flex-direction: column;
  gap: 16px;
  padding: 16px;
  padding-bottom: 32px;
}

.page-risk-alert {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 14px;
  border: 1px solid rgba(198, 40, 40, .24);
  border-radius: 14px;
  color: #8f1d1d;
  background: rgba(255, 69, 58, .09);
}

.page-risk-alert--cooldown {
  border-color: rgba(255, 159, 10, .28);
  color: #8a5200;
  background: rgba(255, 159, 10, .10);
}

.page-risk-alert__copy {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
  font-size: 12px;
  line-height: 1.4;
}

.page-risk-alert__copy strong { font-size: 13px; }
.page-risk-alert__copy span { overflow-wrap: anywhere; }

.page-risk-alert__action {
  flex-shrink: 0;
  padding: 8px 10px;
  border: 0;
  border-radius: 10px;
  color: #fff;
  background: #c62828;
  font: inherit;
  font-size: 12px;
}

.page-risk-alert__action:disabled { opacity: .55; }

.page__empty {
  flex: 1;
  display: flex;
  align-items: center;
  justify-content: center;
  color: rgba(28,28,30,.55);
  font-size: 14px;
}

/* Capability Cards */
.cap-section {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 10px;
}

.cap-card {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 14px 16px;
  border-radius: 14px;
  border: 1px solid;
}

.cap-card--ok {
  background: rgba(52, 199, 89, 0.06);
  border-color: rgba(52, 199, 89, 0.2);
}

.cap-card--err {
  background: rgba(255, 59, 48, 0.06);
  border-color: rgba(255, 59, 48, 0.2);
}

.cap-card__dot {
  width: 10px;
  height: 10px;
  border-radius: 50%;
  flex-shrink: 0;
}

.cap-card--ok .cap-card__dot { background: #30D158; }
.cap-card--err .cap-card__dot { background: #FF453A; }

.cap-card__text {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.cap-card__label {
  font-size: 15px;
  font-weight: 600;
  color: #1c1c1e;
}

.cap-card--ok .cap-card__label { color: #30D158; }
.cap-card--err .cap-card__label { color: #FF453A; }

.cap-card__desc {
  font-size: 12px;
  color: rgba(28,28,30,.55);
  line-height: 1.3;
}

.page__account-name {
  font-size: 17px;
  font-weight: 600;
  color: #1c1c1e;
  margin-bottom: -4px;
}

.act-btn--card {
  flex-shrink: 0;
  flex: 0;
  padding: 8px 12px;
  font-size: 13px;
}

/* Action Buttons */
.action-row {
  display: flex;
  gap: 10px;
}

.action-row--sub {
  margin-top: -6px;
}

.act-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  padding: 12px 16px;
  font-size: 15px;
  font-weight: 600;
  border-radius: 12px;
  border: none;
  cursor: pointer;
  -webkit-tap-highlight-color: transparent;
  letter-spacing: -0.01em;
  transition: all 0.15s ease;
  flex: 1;
}

.act-btn svg { width: 16px; height: 16px; }

.act-btn--success {
  background: #30D158;
  color: white;
  box-shadow: 0 4px 12px rgba(52, 199, 89, 0.3);
}

.act-btn--danger {
  background: #FF453A;
  color: white;
  box-shadow: 0 4px 12px rgba(255, 59, 48, 0.3);
}

.act-btn--outline {
  background: rgba(0, 122, 255, 0.08);
  color: #0A84FF;
  border: 1px solid rgba(0, 122, 255, 0.2);
}

.act-btn--tiny {
  padding: 6px 12px;
  font-size: 13px;
  font-weight: 500;
  background: rgba(0, 122, 255, 0.08);
  color: #0A84FF;
  border-radius: 8px;
  flex: 0;
}

.act-btn:active { transform: scale(0.97); }

/* Credential Section */
.cred-section {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.cred-block {
  background: white;
  border-radius: 14px;
  border: 1px solid rgba(60,60,67,.12);
  overflow: hidden;
}

.cred-block__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 14px 16px;
  border-bottom: 1px solid rgba(0, 0, 0, 0.04);
}

.cred-block__left {
  display: flex;
  align-items: center;
  gap: 10px;
}

.cred-block__icon {
  width: 32px;
  height: 32px;
  border-radius: 10px;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.cred-block__icon svg { width: 16px; height: 16px; }

.cred-block__icon--cookie {
  background: rgba(255, 149, 0, 0.12);
  color: #FF9F0A;
}

.cred-block__icon--token {
  background: rgba(52, 199, 89, 0.12);
  color: #30D158;
}

.cred-block__icon--h5 {
  background: rgba(0, 122, 255, 0.12);
  color: #0A84FF;
}

.cred-block__name {
  font-size: 15px;
  font-weight: 600;
  color: #1c1c1e;
}

.cred-block__status {
  font-size: 12px;
  font-weight: 600;
  padding: 3px 10px;
  border-radius: 8px;
  background: rgba(0, 0, 0, 0.05);
}

.cred-block__body {
  padding: 12px 16px;
}

.cred-block__code {
  font-family: 'SF Mono', 'Menlo', 'Monaco', monospace;
  font-size: 11px;
  color: rgba(28,28,30,.55);
  line-height: 1.5;
  word-break: break-all;
  background: rgba(0, 0, 0, 0.03);
  padding: 10px;
  border-radius: 8px;
  max-height: 120px;
  overflow-y: auto;
  scrollbar-width: none;
}

.cred-block__code::-webkit-scrollbar { display: none; }

.cred-block__meta {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: 8px;
  font-size: 11px;
  color: rgba(28,28,30,.55);
}

.cred-block__copy {
  width: 28px;
  height: 28px;
  display: flex;
  align-items: center;
  justify-content: center;
  background: rgba(0, 122, 255, 0.08);
  border: none;
  border-radius: 8px;
  color: #0A84FF;
  cursor: pointer;
  -webkit-tap-highlight-color: transparent;
}

.cred-block__copy svg { width: 14px; height: 14px; }

.cred-block__empty {
  padding: 14px 16px;
  font-size: 13px;
  color: rgba(28,28,30,.55);
  font-style: italic;
}

.cred-block__foot {
  padding: 10px 16px;
  border-top: 1px solid rgba(0, 0, 0, 0.04);
  display: flex;
  align-items: center;
}

.cred-block__expire {
  font-size: 12px;
  color: rgba(28,28,30,.55);
}

/* Log Section */
.log-section {
  margin-top: 4px;
}

.log-section__header {
  margin-bottom: 10px;
}

.log-section__title {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 15px;
  font-weight: 600;
  color: #1c1c1e;
}

.log-section__title svg { width: 16px; height: 16px; color: rgba(28,28,30,.55); }

.log-container {
  background: #1c1c1e;
  border-radius: 12px;
  padding: 12px;
  font-family: 'SF Mono', 'Menlo', 'Monaco', monospace;
  font-size: 12px;
  max-height: 200px;
  overflow-y: auto;
  scrollbar-width: none;
}

.log-container::-webkit-scrollbar { display: none; }

.log-entry {
  display: flex;
  gap: 8px;
  margin-bottom: 6px;
  line-height: 1.5;
}

.log-entry:last-child { margin-bottom: 0; }

.log-entry__time {
  color: rgba(28,28,30,.55);
  font-size: 11px;
  flex-shrink: 0;
}

.log-entry__desc {
  color: #e5e5e7;
  flex: 1;
  min-width: 0;
  word-break: break-all;
}

.log-entry__status {
  flex-shrink: 0;
  font-weight: 500;
}

.log-empty {
  text-align: center;
  color: rgba(28,28,30,.55);
  padding: 16px;
  font-size: 12px;
}

/* Transition */
.slide-enter-active,
.slide-leave-active {
  transition: all 0.25s ease;
}

.slide-enter-from,
.slide-leave-to {
  opacity: 0;
  transform: translateY(-8px);
}

/* Small screens */
@media screen and (max-width: 380px) {
  .page__body {
    padding: 12px;
    gap: 12px;
  }

  .cap-card { padding: 12px; }
  .act-btn { padding: 10px 14px; font-size: 14px; }
}
</style>
