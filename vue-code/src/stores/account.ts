import { computed, ref } from 'vue'
import { defineStore } from 'pinia'
import { getAccountList } from '@/api/account'
import type { Account } from '@/types'

const CURRENT_ACCOUNT_KEY = 'xianyu_current_account_id'

function loadPersistedAccountId(): number | null {
  const value = localStorage.getItem(CURRENT_ACCOUNT_KEY)
  if (!value) return null
  const id = Number(value)
  return Number.isSafeInteger(id) && id > 0 ? id : null
}

export const useAccountStore = defineStore('account', () => {
  const accounts = ref<Account[]>([])
  const currentAccountId = ref<number | null>(loadPersistedAccountId())
  const loading = ref(false)
  const currentAccount = computed(() =>
    accounts.value.find(account => Number(account.id) === currentAccountId.value) || null
  )

  let fetchSeq = 0
  let fetchPromise: Promise<Account[]> | null = null
  let hasFetched = false

  async function fetchAccounts(force = false): Promise<Account[]> {
    if (fetchPromise && !force) return fetchPromise
    if (hasFetched && !force) return accounts.value

    const requestSeq = ++fetchSeq
    loading.value = true
    const request = (async () => {
      const response = await getAccountList()
      if (response.code !== 0 && response.code !== 200) {
        throw new Error(response.msg || '获取账号列表失败')
      }
      const nextAccounts = (response.data?.accounts || []).map(account => ({
        ...account,
        id: Number(account.id)
      }))
      if (requestSeq === fetchSeq) {
        accounts.value = nextAccounts
        hasFetched = true
        ensureValidSelection()
      }
      return nextAccounts
    })()
    fetchPromise = request
    try {
      return await request
    } finally {
      if (requestSeq === fetchSeq) {
        loading.value = false
        fetchPromise = null
      }
    }
  }

  function setCurrentAccountId(id: number | null): void {
    if (id === null) {
      currentAccountId.value = null
      localStorage.removeItem(CURRENT_ACCOUNT_KEY)
      return
    }
    const normalizedId = Number(id)
    if (!accounts.value.some(account => Number(account.id) === normalizedId)) {
      ensureValidSelection()
      return
    }
    currentAccountId.value = normalizedId
    localStorage.setItem(CURRENT_ACCOUNT_KEY, String(normalizedId))
  }

  function ensureValidSelection(): number | null {
    const hasCurrent = currentAccountId.value !== null
      && accounts.value.some(account => Number(account.id) === currentAccountId.value)
    if (!hasCurrent) {
      const fallbackId = accounts.value.length > 0 ? Number(accounts.value[0]!.id) : null
      currentAccountId.value = fallbackId
    }
    if (currentAccountId.value === null) {
      localStorage.removeItem(CURRENT_ACCOUNT_KEY)
    } else {
      localStorage.setItem(CURRENT_ACCOUNT_KEY, String(currentAccountId.value))
    }
    return currentAccountId.value
  }

  return {
    accounts,
    currentAccountId,
    currentAccount,
    loading,
    fetchAccounts,
    setCurrentAccountId,
    ensureValidSelection
  }
})
