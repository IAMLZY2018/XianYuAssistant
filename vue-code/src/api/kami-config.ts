import { request } from '@/utils/request';

export interface KamiConfig {
  id: number;
  xianyuAccountId: number;
  aliasName: string;
  alertEnabled?: number;
  alertThresholdType?: number;
  alertThresholdValue?: number;
  alertEmail?: string;
  totalCount: number;
  usedCount: number;
  availableCount: number;
  createTime: string;
  updateTime: string;
}

export interface KamiItem {
  id: number;
  kamiConfigId: number;
  kamiContent: string;
  status: number;
  orderId: string | null;
  usedTime: string | null;
  sortOrder: number;
  createTime: string;
}

export interface SaveKamiConfigReq {
  id?: number;
  xianyuAccountId: number;
  aliasName?: string;
  alertEnabled?: number;
  alertThresholdType?: number;
  alertThresholdValue?: number;
  alertEmail?: string;
}

export interface QueryKamiItemsReq {
  xianyuAccountId: number;
  kamiConfigId: number;
  status?: number;
  keyword?: string;
}

export function saveKamiConfig(data: SaveKamiConfigReq) {
  return request<KamiConfig>({
    url: '/kami-config/save',
    method: 'POST',
    data
  });
}

export function getKamiConfigsByAccountId(xianyuAccountId: number) {
  return request<KamiConfig[]>({
    url: '/kami-config/list',
    method: 'POST',
    params: { xianyuAccountId }
  });
}

export function getKamiConfigById(id: number, xianyuAccountId: number) {
  return request<KamiConfig>({
    url: '/kami-config/detail',
    method: 'POST',
    params: { id, xianyuAccountId }
  });
}

export function deleteKamiConfig(id: number, xianyuAccountId: number) {
  return request({
    url: '/kami-config/delete',
    method: 'POST',
    params: { id, xianyuAccountId }
  });
}

export function addKamiItem(data: { xianyuAccountId: number; kamiConfigId: number; kamiContent: string }) {
  return request<KamiItem>({
    url: '/kami-config/item/add',
    method: 'POST',
    data
  });
}

export function batchImportKamiItems(data: { xianyuAccountId: number; kamiConfigId: number; kamiContents: string }) {
  return request<number>({
    url: '/kami-config/item/batchImport',
    method: 'POST',
    data
  });
}

export function getKamiItemsByConfigId(kamiConfigId: number, xianyuAccountId: number) {
  return request<KamiItem[]>({
    url: '/kami-config/item/list',
    method: 'POST',
    params: { kamiConfigId, xianyuAccountId }
  });
}

export function queryKamiItems(data: QueryKamiItemsReq) {
  return request<KamiItem[]>({
    url: '/kami-config/item/query',
    method: 'POST',
    data
  });
}

export function deleteKamiItem(id: number, xianyuAccountId: number) {
  return request({
    url: '/kami-config/item/delete',
    method: 'POST',
    params: { id, xianyuAccountId }
  });
}

export function resetKamiItem(id: number, xianyuAccountId: number) {
  return request({
    url: '/kami-config/item/reset',
    method: 'POST',
    params: { id, xianyuAccountId }
  });
}

export function exportKamiItems(data: { xianyuAccountId: number; kamiConfigId: number; includeUnused: boolean; includeUsed: boolean }) {
  return request<KamiItem[]>({
    url: '/kami-config/item/export',
    method: 'POST',
    data
  });
}
