import { request } from '@/utils/request'
import type { ApiResponse, QRLoginSession } from '@/types'

// 生成二维码；更新已有账号时传入目标账号 ID，由后端校验 UNB 后再保存。
export function generateQRCode(targetAccountId?: number) {
  return request<QRLoginSession>({
    url: '/qrlogin/generate',
    method: 'POST',
    data: targetAccountId === undefined ? {} : { targetAccountId }
  })
}

// 查询二维码状态
export function getQRCodeStatus(sessionId: string) {
  return request<QRLoginSession>({
    url: `/qrlogin/status/${sessionId}`,
    method: 'POST'
  })
}

// 获取 Cookie
export function getQRCodeCookies(sessionId: string) {
  return request<{ cookies: string; unb: string }>({
    url: `/qrlogin/cookies/${sessionId}`,
    method: 'POST'
  })
}

// 清理过期会话
export function cleanupQRSessions() {
  return request({
    url: '/qrlogin/cleanup',
    method: 'POST'
  })
}
