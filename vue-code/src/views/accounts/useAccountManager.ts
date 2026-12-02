import { ref, reactive } from 'vue'
import { storeToRefs } from 'pinia'
import { deleteAccount as deleteAccountApi } from '@/api/account'
import { showSuccess, showError } from '@/utils'
import type { Account } from '@/types'
import { useAccountStore } from '@/stores/account'

export function useAccountManager() {
  const loading = ref(false)
  const accountStore = useAccountStore()
  const { accounts } = storeToRefs(accountStore)
  
  const dialogs = reactive({
    add: false,
    manualAdd: false,
    qrLogin: false,
    deleteConfirm: false
  })
  
  const currentAccount = ref<Account | null>(null)
  const deleteAccountId = ref<number | null>(null)

  // 加载账号列表
  const loadAccounts = async () => {
    loading.value = true;
    try {
      await accountStore.fetchAccounts(true)
      accountStore.ensureValidSelection()
    } catch (error: any) {
      // 只有在错误消息未显示过时才弹出提示（避免重复显示）
      if (!error.messageShown) {
        showError('加载账号列表失败: ' + error.message);
      }
      accountStore.ensureValidSelection()
    } finally {
      loading.value = false;
    }
  };

  // 显示添加对话框
  const showAddDialog = () => {
    currentAccount.value = null;
    dialogs.add = true;
  };

  // 显示手动添加对话框
  const showManualAddDialog = () => {
    dialogs.manualAdd = true;
  };

  // 显示扫码登录对话框
  const showQRLoginDialog = () => {
    dialogs.qrLogin = true;
  };

  // 编辑账号
  const editAccount = (account: Account) => {
    currentAccount.value = account;
    dialogs.add = true;
  };

  // 删除账号
  const deleteAccount = (id: number) => {
    deleteAccountId.value = id;
    dialogs.deleteConfirm = true;
  };

  // 确认删除账号
  const confirmDelete = async () => {
    if (!deleteAccountId.value) return;
    
    try {
      const response = await deleteAccountApi({ id: deleteAccountId.value });
      if (response.code === 0 || response.code === 200) {
        showSuccess('账号删除成功');
        dialogs.deleteConfirm = false;
        await loadAccounts();
      } else {
        throw new Error(response.msg || '删除失败');
      }
    } catch (error: any) {
      // 只有在错误消息未显示过时才弹出提示（避免重复显示）
      if (!error.messageShown) {
        showError('删除失败: ' + error.message);
      }
    }
  };

  return {
    loading,
    accounts,
    dialogs,
    currentAccount,
    deleteAccountId,
    loadAccounts,
    showAddDialog,
    showManualAddDialog,
    showQRLoginDialog,
    editAccount,
    deleteAccount,
    confirmDelete
  }
}
