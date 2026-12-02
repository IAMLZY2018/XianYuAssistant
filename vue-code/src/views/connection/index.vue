<script setup lang="ts">
import { ref, onMounted, onUnmounted, computed } from 'vue'
import { useRouter } from 'vue-router'
import { useConnectionManager } from './useConnectionManager'
import ConnectionCard from './components/ConnectionCard.vue'
import ConnectionDetail from './components/ConnectionDetail.vue'

import IconLink from '@/components/icons/IconLink.vue'

const router = useRouter()

const {
  loading,
  bulkLoading,
  accounts,
  selectedAccountId,
  allConnectionStatuses,
  startupStatus,
  loadAllConnectionStatuses,
  selectAccount,
  handleStartAllConnections,
  handleStopAllConnections,
  handleRefresh,
} = useConnectionManager()

// Responsive
const isMobile = ref(false)
const checkScreenSize = () => {
  isMobile.value = window.innerWidth < 768
}

// Build connection map for card display
const connectionMap = computed(() => {
  const map = new Map<number, {
    connected?: boolean
    cookieStatus?: number | null
    tokenExpireTime?: number
    riskLevel?: string
    riskReason?: string | null
  }>()
  for (const [accountId, status] of allConnectionStatuses.value) {
    map.set(accountId, {
      connected: status.connected,
      cookieStatus: status.cookieStatus,
      tokenExpireTime: status.tokenExpireTime,
      riskLevel: status.riskLevel,
      riskReason: status.riskReason
    })
  }
  return map
})

const connectedCount = computed(() => [...allConnectionStatuses.value.values()]
  .filter(status => status.connected).length)
const startupProgress = computed(() => {
  const total = startupStatus.value?.total || 0
  if (!total) return 0
  return Math.min(100, Math.round(((startupStatus.value?.processed || 0) / total) * 100))
})

const selectedAccountName = computed(() => {
  if (!selectedAccountId.value) return ''
  const acc = accounts.value.find(a => Number(a.id) === selectedAccountId.value)
  return acc?.accountNote || acc?.unb || ''
})

// Handle account select
const handleSelectAccount = (account: any) => {
  const id = Number(account.id)
  if (isMobile.value) {
    router.push(`/connection/${id}`)
  } else {
    selectAccount(id)
  }
}

const handleStatusChanged = () => {
  void loadAllConnectionStatuses()
}

onMounted(() => {
  checkScreenSize()
  window.addEventListener('resize', checkScreenSize)
})

onUnmounted(() => {
  window.removeEventListener('resize', checkScreenSize)
})
</script>

<template>
  <div class="connection">
    <!-- Page Header -->
    <header class="connection__header">
      <div class="connection__title-row">
        <h1 class="connection__title mobile-hidden">连接管理</h1>
      </div>
    </header>

    <!-- Content Card -->
    <section class="connection__content">
      <div class="connection__toolbar">
        <span class="connection__list-title">
          账号列表
          <span v-if="accounts.length" class="connection__count">{{ accounts.length }}</span>
          <span class="connection__online-count">在线 {{ connectedCount }}/{{ accounts.length }}</span>
        </span>
        <div class="connection__bulk-actions">
          <button class="btn btn--primary" :disabled="bulkLoading || startupStatus?.status === 'starting'" @click="handleStartAllConnections">
            一键全部启动（错峰）
          </button>
          <button class="btn btn--secondary" :disabled="bulkLoading || accounts.length === 0" @click="handleStopAllConnections">
            全部断开
          </button>
          <button class="btn btn--ghost" :disabled="bulkLoading" @click="handleRefresh">
            刷新状态
          </button>
        </div>
      </div>

      <div v-if="startupStatus?.status === 'starting'" class="connection__startup-progress" role="status" aria-live="polite">
        <div class="connection__startup-copy">
          <span>{{ startupStatus.message || '正在错峰启动账号' }}</span>
          <span>{{ startupStatus.processed }}/{{ startupStatus.total }}</span>
        </div>
        <div class="connection__startup-track">
          <div class="connection__startup-value" :style="{ width: `${startupProgress}%` }"></div>
        </div>
      </div>

      <!-- Desktop: Split layout -->
      <div v-if="!isMobile" class="connection__split">
        <div class="connection__list">
          <ConnectionCard
            :accounts="accounts"
            :connections="connectionMap"
            :selected-id="selectedAccountId"
            :loading="loading"
            @select="handleSelectAccount"
          />
        </div>
        <div class="connection__detail">
          <ConnectionDetail
            :account-id="selectedAccountId"
            :account-name="selectedAccountName"
            :batch-status="selectedAccountId ? allConnectionStatuses.get(selectedAccountId) || null : null"
            @status-changed="handleStatusChanged"
          />
        </div>
      </div>

      <!-- Mobile: List only, click to navigate -->
      <div v-else class="connection__scroll-wrap">
        <ConnectionCard
          :accounts="accounts"
          :connections="connectionMap"
          :selected-id="selectedAccountId"
          :loading="loading"
          @select="handleSelectAccount"
        />
      </div>
    </section>
  </div>
</template>

<style scoped src="./connection.css"></style>

<style scoped>
 .connection__toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px;
 }

.connection__online-count {
  margin-left: 8px;
  color: rgba(28, 28, 30, .55);
  font-size: 12px;
  font-weight: 500;
}

.connection__bulk-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.connection__bulk-actions .btn {
  height: 32px;
  padding: 0 12px;
  font-size: 12px;
}

.connection__bulk-actions .btn:disabled {
  opacity: .5;
  cursor: not-allowed;
}

.connection__startup-progress {
  margin: 0 16px 12px;
  padding: 10px 12px;
  border: 1px solid rgba(10, 132, 255, .18);
  border-radius: 12px;
  background: rgba(10, 132, 255, .06);
}

.connection__startup-copy {
  display: flex;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 8px;
  color: #1c1c1e;
  font-size: 12px;
}

.connection__startup-track {
  height: 6px;
  overflow: hidden;
  border-radius: 999px;
  background: rgba(10, 132, 255, .14);
}

.connection__startup-value {
  height: 100%;
  border-radius: inherit;
  background: #0a84ff;
  transition: width .25s ease;
}

/* Split layout for desktop */
.connection__split {
  flex: 1;
  display: flex;
  min-height: 0;
  overflow: hidden;
}

.connection__list {
  flex: 0 0 320px;
  min-width: 280px;
  max-width: 400px;
  overflow-y: auto;
  scrollbar-width: thin;
  scrollbar-color: rgba(0, 0, 0, 0.12) transparent;
}

.connection__list::-webkit-scrollbar {
  width: 6px;
}

.connection__list::-webkit-scrollbar-track {
  background: transparent;
}

.connection__list::-webkit-scrollbar-thumb {
  background: rgba(0, 0, 0, 0.12);
  border-radius: 3px;
}

.connection__detail {
  flex: 1;
  min-width: 0;
  border-left: 1px solid rgba(60,60,67,.12);
  overflow: hidden;
}

.connection__count {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 20px;
  height: 20px;
  padding: 0 6px;
  font-size: 11px;
  font-weight: 600;
  color: #fff;
  background: rgba(0, 0, 0, 0.15);
  border-radius: 10px;
  margin-left: 6px;
  vertical-align: middle;
}

@media screen and (max-width: 768px) {
  .connection__bulk-actions {
    width: 100%;
  }

  .connection__bulk-actions .btn {
    flex: 1;
    padding: 0 8px;
  }

  .connection__split {
    flex-direction: column;
  }

  .connection__detail {
    display: none;
  }
}

@media screen and (max-width: 1100px) {
  .connection__detail {
    width: 360px;
  }
}

@media screen and (max-width: 900px) {
  .connection__detail {
    width: 320px;
  }
}
</style>
