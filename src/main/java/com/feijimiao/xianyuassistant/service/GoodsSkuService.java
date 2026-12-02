package com.feijimiao.xianyuassistant.service;

import com.feijimiao.xianyuassistant.entity.XianyuGoodsSku;

import java.util.List;

public interface GoodsSkuService {

    List<XianyuGoodsSku> listByAccountIdAndXyGoodsId(Long accountId, String xyGoodsId);

    int countByAccountIdAndXyGoodsId(Long accountId, String xyGoodsId);

    void saveSkus(String xyGoodsId, Long xianyuAccountId, List<XianyuGoodsSku> skuList);

    void deleteByAccountIdAndXyGoodsId(Long accountId, String xyGoodsId);
}
