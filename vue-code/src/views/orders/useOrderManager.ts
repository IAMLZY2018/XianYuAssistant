import { ref, reactive, computed, onMounted, nextTick } from 'vue'
import { useRoute } from 'vue-router'
import { storeToRefs } from 'pinia'
import { queryDeliveryRecordList, confirmShipment } from '@/api/order'
import { getGoodsList, type GoodsItemWithConfig } from '@/api/goods'
import type { DeliveryRecordVO, DeliveryRecordQueryReq } from '@/api/order'
import { showSuccess, showError, showConfirm, showInfo } from '@/utils'
import { formatTime } from '@/utils'
import { useAccountStore } from '@/stores/account'

export interface DeliveryRecordItem extends DeliveryRecordVO {
  confirming?: boolean
}

export function useOrderManager() {
  const route = useRoute()
  const accountStore = useAccountStore()
  const { accounts, currentAccountId } = storeToRefs(accountStore)
  const loading = ref(false)
  const orderList = ref<DeliveryRecordItem[]>([])
  const total = ref(0)
  let orderRequestSeq = 0
  let goodsRequestSeq = 0

  const goodsList = ref<GoodsItemWithConfig[]>([])
  const goodsTotal = ref(0)
  const goodsLoading = ref(false)
  const goodsListRef = ref<HTMLElement | null>(null)
  const goodsCurrentPage = ref(1)
  const onlyOnSale = ref(true)
  const selectedGoodsId = ref<string | null>(null)

  const queryParams = reactive<DeliveryRecordQueryReq>({
    pageNum: 1,
    pageSize: 20
  })

  const dialogs = reactive({
    confirmShipment: false,
    filter: false
  })

  const confirmTarget = ref<DeliveryRecordItem | null>(null)

  const totalPages = computed(() => Math.ceil(total.value / (queryParams.pageSize || 20)))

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
      queryParams.xianyuAccountId = currentAccountId.value ?? undefined
      if (currentAccountId.value) {
        await Promise.all([loadGoods(), loadOrders()])
      } else {
        clearAccountData()
      }
    } catch (error: any) {
      console.error('加载账号列表失败:', error)
    }
  }

  const handleAccountChange = () => {
    accountStore.setCurrentAccountId(queryParams.xianyuAccountId ?? null)
    queryParams.xianyuAccountId = currentAccountId.value ?? undefined
    queryParams.pageNum = 1
    queryParams.keyword = undefined
    selectedGoodsId.value = null
    goodsCurrentPage.value = 1
    goodsList.value = []
    loadGoods()
    loadOrders()
  }

  const loadGoods = async () => {
    if (!queryParams.xianyuAccountId) {
      goodsRequestSeq++
      goodsList.value = []
      goodsTotal.value = 0
      goodsLoading.value = false
      return
    }

    const accountId = queryParams.xianyuAccountId
    const requestSeq = ++goodsRequestSeq
    goodsLoading.value = true
    try {
      const params = {
        xianyuAccountId: accountId,
        onlyOnSale: onlyOnSale.value,
        pageNum: goodsCurrentPage.value,
        pageSize: 20
      }

      const response = await getGoodsList(params)
      if (requestSeq !== goodsRequestSeq || accountId !== currentAccountId.value) return
      if (response.code === 0 || response.code === 200) {
        if (goodsCurrentPage.value === 1) {
          goodsList.value = response.data?.itemsWithConfig || []
        } else {
          goodsList.value.push(...(response.data?.itemsWithConfig || []))
        }
        goodsTotal.value = response.data?.totalCount || 0
        checkAndLoadMore()
      } else {
        throw new Error(response.msg || '获取商品列表失败')
      }
    } catch (error: any) {
      console.error('加载商品列表失败:', error)
      if (requestSeq === goodsRequestSeq && accountId === currentAccountId.value) {
        goodsList.value = []
        goodsTotal.value = 0
      }
    } finally {
      if (requestSeq === goodsRequestSeq) goodsLoading.value = false
    }
  }

  const checkAndLoadMore = () => {
    nextTick(() => {
      if (!goodsListRef.value) return
      const { scrollHeight, clientHeight } = goodsListRef.value
      if (scrollHeight <= clientHeight && goodsList.value.length < goodsTotal.value) {
        goodsCurrentPage.value++
        loadGoods()
      }
    })
  }

  const handleGoodsScroll = () => {
    if (!goodsListRef.value || goodsLoading.value) return
    const { scrollTop, scrollHeight, clientHeight } = goodsListRef.value
    if (scrollTop + clientHeight >= scrollHeight - 50) {
      if (goodsList.value.length < goodsTotal.value) {
        goodsCurrentPage.value++
        loadGoods()
      }
    }
  }

  const selectGoods = (goods: GoodsItemWithConfig) => {
    if (selectedGoodsId.value === goods.item.xyGoodId) {
      clearGoodsFilter()
      return
    }
    selectedGoodsId.value = goods.item.xyGoodId
    queryParams.xyGoodsId = goods.item.xyGoodId
    queryParams.pageNum = 1
    loadOrders()
  }

  const clearGoodsFilter = () => {
    selectedGoodsId.value = null
    queryParams.xyGoodsId = undefined
    queryParams.pageNum = 1
    loadOrders()
  }

  const toggleOnlyOnSale = () => {
    onlyOnSale.value = !onlyOnSale.value
    goodsCurrentPage.value = 1
    selectedGoodsId.value = null
    queryParams.xyGoodsId = undefined
    loadGoods()
  }

  const getStatusColor = (state: number) => {
    return state === 1 ? '#34c759' : '#ff3b30'
  }

  const getStatusBg = (state: number) => {
    return state === 1 ? 'rgba(52, 199, 89, 0.1)' : 'rgba(255, 59, 48, 0.1)'
  }

  const getStatusText = (state: number) => {
    return state === 1 ? '成功' : '失败'
  }

  const loadOrders = async () => {
    if (!queryParams.xianyuAccountId) {
      orderRequestSeq++
      orderList.value = []
      total.value = 0
      loading.value = false
      return
    }
    const accountId = queryParams.xianyuAccountId
    const requestSeq = ++orderRequestSeq
    loading.value = true
    try {
      const response = await queryDeliveryRecordList(queryParams)
      if (requestSeq !== orderRequestSeq || accountId !== currentAccountId.value) return
      orderList.value = (response.data?.records || []).map(item => ({
        ...item,
        confirming: false
      }))
      total.value = response.data?.total || 0
    } catch (error: any) {
      console.error('查询发货记录失败:', error)
      // 只有在错误消息未显示过时才弹出提示（避免重复显示）
      if (!error.messageShown) {
        showError('查询发货记录失败: ' + (error.message || '未知错误'))
      }
      if (requestSeq === orderRequestSeq && accountId === currentAccountId.value) {
        orderList.value = []
        total.value = 0
      }
    } finally {
      if (requestSeq === orderRequestSeq) loading.value = false
    }
  }

  const clearAccountData = () => {
    orderRequestSeq++
    goodsRequestSeq++
    queryParams.xianyuAccountId = undefined
    orderList.value = []
    total.value = 0
    goodsList.value = []
    goodsTotal.value = 0
    loading.value = false
    goodsLoading.value = false
  }

  const handleReset = () => {
    queryParams.keyword = undefined
    queryParams.pageNum = 1
    loadOrders()
  }

  const handlePageChange = (page: number) => {
    queryParams.pageNum = page
    loadOrders()
  }

  const handleSizeChange = (size: number) => {
    queryParams.pageSize = size
    queryParams.pageNum = 1
    loadOrders()
  }

  const copySId = (sid: string) => {
    navigator.clipboard.writeText(sid).then(() => {
      showSuccess('已复制')
    }).catch(() => {
      showError('复制失败')
    })
  }

  const handleConfirmShipment = async (row: DeliveryRecordItem) => {
    if (!row.orderId) {
      showError('订单ID为空')
      return
    }
    try {
      row.confirming = true
      await confirmShipment({
        xianyuAccountId: (row as any).xianyuAccountId,
        orderId: row.orderId
      })

      showSuccess('确认发货成功')
      loadOrders()
    } catch (error: any) {
      showError('确认发货失败: ' + (error.message || '未知错误'))
    } finally {
      row.confirming = false
    }
  }

  return {
    loading,
    orderList,
    total,
    accounts,
    goodsList,
    goodsTotal,
    goodsLoading,
    goodsListRef,
    goodsCurrentPage,
    onlyOnSale,
    selectedGoodsId,
    queryParams,
    dialogs,
    confirmTarget,
    totalPages,
    loadAccounts,
    loadOrders,
    loadGoods,
    handleAccountChange,
    handleReset,
    handlePageChange,
    handleSizeChange,
    copySId,
    handleConfirmShipment,
    handleGoodsScroll,
    selectGoods,
    clearGoodsFilter,
    toggleOnlyOnSale,
    getStatusColor,
    getStatusBg,
    getStatusText,
    formatTime
  }
}
