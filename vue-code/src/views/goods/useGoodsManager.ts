import { ref, reactive, computed, onUnmounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { storeToRefs } from 'pinia'
import {
  getGoodsList,
  refreshGoods,
  updateAutoDeliveryStatus,
  updateAutoReplyStatus,
  deleteItem,
  syncSingleItem,
  getSyncProgress,
  checkSyncing
} from '@/api/goods'
import { showSuccess, showError, showInfo, showConfirm } from '@/utils'
import { getGoodsStatusText, formatPrice, formatTime } from '@/utils'
import type { GoodsItemWithConfig, SyncProgressResponse } from '@/api/goods'
import { useAccountStore } from '@/stores/account'

export function useGoodsManager() {
  const route = useRoute()
  const router = useRouter()
  const accountStore = useAccountStore()
  const { accounts, currentAccountId } = storeToRefs(accountStore)

  const loading = ref(false)
  const refreshing = ref(false)
  const selectedAccountId = computed({
    get: () => currentAccountId.value,
    set: (id: number | null) => accountStore.setCurrentAccountId(id)
  })
  const statusFilter = ref<string>('')
  const goodsList = ref<GoodsItemWithConfig[]>([])
  const currentPage = ref(1)
  const pageSize = ref(20)
  const total = ref(0)
  let requestSeq = 0

  const dialogs = reactive({
    detail: false,
    deleteConfirm: false,
    filter: false
  })

  const selectedGoodsId = ref<string>('')
  const selectedGoods = ref<GoodsItemWithConfig | null>(null)
  const deleteTarget = ref<{ id: string; title: string } | null>(null)

  const syncProgress = ref<SyncProgressResponse | null>(null)
  const syncing = ref(false)
  let syncProgressTimer: ReturnType<typeof setInterval> | null = null

  const stopSyncPolling = () => {
    if (syncProgressTimer) {
      clearInterval(syncProgressTimer)
      syncProgressTimer = null
    }
  }

  const pollSyncProgress = async (syncId: string) => {
    try {
      const response = await getSyncProgress(syncId)
      if (response.code === 0 || response.code === 200) {
        if (response.data) {
          syncProgress.value = response.data
          if (response.data.isCompleted || !response.data.isRunning) {
            stopSyncPolling()
            syncing.value = false
            refreshing.value = false
            if (response.data.successCount && response.data.successCount > 0) {
              showSuccess(`详情同步完成: 成功${response.data.successCount}个, 失败${response.data.failedCount}个`)
            }
            await loadGoods()
          }
        }
      }
    } catch (error) {
      console.error('获取同步进度失败:', error)
    }
  }

  const startSyncPolling = (syncId: string) => {
    stopSyncPolling()
    syncing.value = true
    syncProgressTimer = setInterval(() => {
      pollSyncProgress(syncId)
    }, 1000)
  }

  onUnmounted(() => {
    stopSyncPolling()
  })

  // Computed
  const totalPages = computed(() => Math.ceil(total.value / pageSize.value))
  const accountName = computed(() => {
    if (!selectedAccountId.value) return ''
    const acc = accounts.value.find(a => a.id === selectedAccountId.value)
    return acc?.accountNote || acc?.unb || ''
  })

  // 加载账号列表
  const loadAccounts = async () => {
    try {
      await accountStore.fetchAccounts()
      const queryValue = Array.isArray(route.query.accountId) ? route.query.accountId[0] : route.query.accountId
      const queryId = queryValue ? Number(queryValue) : null
      if (queryId && accounts.value.some(account => Number(account.id) === queryId)) {
        accountStore.setCurrentAccountId(queryId)
      } else {
        accountStore.ensureValidSelection()
      }
      if (selectedAccountId.value) await loadGoods()
      else {
        requestSeq++
        goodsList.value = []
        total.value = 0
      }
    } catch (error: any) {
      console.error('加载账号列表失败:', error)
    }
  }

  // 加载商品列表
  const loadGoods = async () => {
    if (!selectedAccountId.value) {
      requestSeq++
      goodsList.value = []
      total.value = 0
      loading.value = false
      return
    }

    const accountId = selectedAccountId.value
    const currentRequestSeq = ++requestSeq
    loading.value = true
    try {
      const params: any = {
        xianyuAccountId: accountId,
        pageNum: currentPage.value,
        pageSize: pageSize.value
      }
      if (statusFilter.value !== '') {
        params.status = parseInt(statusFilter.value)
      }
      const response = await getGoodsList(params)
      if (currentRequestSeq !== requestSeq || accountId !== selectedAccountId.value) return
      if (response.code === 0 || response.code === 200) {
        goodsList.value = response.data?.itemsWithConfig || []
        total.value = response.data?.totalCount || 0
      }
    } catch (error: any) {
      console.error('加载商品列表失败:', error)
      if (currentRequestSeq === requestSeq && accountId === selectedAccountId.value) {
        goodsList.value = []
        total.value = 0
      }
    } finally {
      if (currentRequestSeq === requestSeq) loading.value = false
    }
  }

  // 刷新商品数据
  const handleRefresh = async () => {
    if (!selectedAccountId.value) {
      showInfo('请先选择账号')
      return
    }
    refreshing.value = true
    try {
      const response = await refreshGoods(selectedAccountId.value)
      if (response.code === 0 || response.code === 200) {
        if (response.data && response.data.success) {
          showSuccess('商品数据刷新成功')
          if (response.data.syncId) {
            startSyncPolling(response.data.syncId)
          } else {
            await loadGoods()
            refreshing.value = false
          }
        } else {
          showError(response.data?.message || '刷新商品数据失败')
          refreshing.value = false
        }
      }
    } catch (error: any) {
      console.error('刷新商品数据失败:', error)
      refreshing.value = false
    }
  }

  // 账号变更
  const handleAccountChange = () => {
    currentPage.value = 1
    goodsList.value = []
    total.value = 0
    selectedGoods.value = null
    loadGoods()
  }

  // 状态筛选
  const handleStatusFilter = () => {
    currentPage.value = 1
    loadGoods()
  }

  // 分页
  const handlePageChange = (page: number) => {
    currentPage.value = page
    loadGoods()
  }

  // 查看详情
  const viewDetail = (xyGoodId: string) => {
    selectedGoodsId.value = xyGoodId
    dialogs.detail = true
  }

  // 配置自动发货
  const configAutoDelivery = (item: GoodsItemWithConfig) => {
    router.push({
      path: '/auto-delivery',
      query: {
        accountId: selectedAccountId.value?.toString(),
        goodsId: item.item.xyGoodId
      }
    })
  }

  // 切换自动发货
  const toggleAutoDelivery = async (item: GoodsItemWithConfig, value: boolean) => {
    if (!selectedAccountId.value) return
    try {
      const response = await updateAutoDeliveryStatus({
        xianyuAccountId: selectedAccountId.value,
        xyGoodsId: item.item.xyGoodId,
        xianyuAutoDeliveryOn: value ? 1 : 0
      })
      if (response.code === 0 || response.code === 200) {
        showSuccess(`自动发货${value ? '开启' : '关闭'}成功`)
        item.xianyuAutoDeliveryOn = value ? 1 : 0
      } else {
        throw new Error(response.msg || '操作失败')
      }
    } catch (error: any) {
      console.error('操作失败:', error)
      item.xianyuAutoDeliveryOn = value ? 0 : 1
    }
  }

  // 切换自动回复
  const toggleAutoReply = async (item: GoodsItemWithConfig, value: boolean) => {
    if (!selectedAccountId.value) return
    try {
      const response = await updateAutoReplyStatus({
        xianyuAccountId: selectedAccountId.value,
        xyGoodsId: item.item.xyGoodId,
        xianyuAutoReplyOn: value ? 1 : 0
      })
      if (response.code === 0 || response.code === 200) {
        showSuccess(`自动回复${value ? '开启' : '关闭'}成功`)
        item.xianyuAutoReplyOn = value ? 1 : 0
      } else {
        throw new Error(response.msg || '操作失败')
      }
    } catch (error: any) {
      console.error('操作失败:', error)
      item.xianyuAutoReplyOn = value ? 0 : 1
    }
  }

  // 删除商品
  const confirmDelete = (xyGoodId: string, title: string) => {
    deleteTarget.value = { id: xyGoodId, title }
    dialogs.deleteConfirm = true
  }

  const executeDelete = async () => {
    if (!selectedAccountId.value || !deleteTarget.value) return
    try {
      const response = await deleteItem({
        xianyuAccountId: selectedAccountId.value,
        xyGoodsId: deleteTarget.value.id
      })
      if (response.code === 0 || response.code === 200) {
        showSuccess('商品删除成功')
        dialogs.deleteConfirm = false
        deleteTarget.value = null
        await loadGoods()
      } else {
        throw new Error(response.msg || '删除失败')
      }
    } catch (error: any) {
      // 只有在错误消息未显示过时才弹出提示（避免重复显示）
      if (!error.messageShown) {
        showError('删除失败: ' + error.message)
      }
    }
  }

  const syncSingleGoods = async (xyGoodId: string) => {
    if (!selectedAccountId.value) return
    try {
      const response = await syncSingleItem({
        xianyuAccountId: selectedAccountId.value,
        xyGoodsId: xyGoodId
      })
      if (response.code === 0 || response.code === 200) {
        showSuccess('同步成功')
        loadGoods()
      } else {
        throw new Error(response.msg || '同步失败')
      }
    } catch (error: any) {
      console.error('同步失败:', error)
    }
  }

  return {
    loading,
    refreshing,
    syncing,
    syncProgress,
    accounts,
    selectedAccountId,
    statusFilter,
    goodsList,
    currentPage,
    pageSize,
    total,
    totalPages,
    accountName,
    dialogs,
    selectedGoodsId,
    selectedGoods,
    deleteTarget,
    loadAccounts,
    loadGoods,
    handleRefresh,
    handleAccountChange,
    handleStatusFilter,
    handlePageChange,
    viewDetail,
    configAutoDelivery,
    toggleAutoDelivery,
    toggleAutoReply,
    confirmDelete,
    executeDelete,
    getGoodsStatusText,
    formatPrice,
    formatTime,
    syncSingleGoods
  }
}
