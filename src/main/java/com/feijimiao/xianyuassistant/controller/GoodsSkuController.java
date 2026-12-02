package com.feijimiao.xianyuassistant.controller;

import com.feijimiao.xianyuassistant.common.ResultObject;
import com.feijimiao.xianyuassistant.entity.XianyuGoodsSku;
import com.feijimiao.xianyuassistant.entity.XianyuGoodsSkuProperty;
import com.feijimiao.xianyuassistant.service.GoodsSkuService;
import com.feijimiao.xianyuassistant.service.GoodsSkuPropertyService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Slf4j
@RestController
@RequestMapping("/api/goods-sku")
@CrossOrigin(origins = "*")
public class GoodsSkuController {

    @Autowired
    private GoodsSkuService goodsSkuService;

    @Autowired
    private GoodsSkuPropertyService goodsSkuPropertyService;

    @Autowired
    private com.feijimiao.xianyuassistant.mapper.XianyuAccountMapper accountMapper;

    @Autowired
    private com.feijimiao.xianyuassistant.mapper.XianyuGoodsInfoMapper goodsInfoMapper;

    @PostMapping("/list")
    public ResultObject<List<XianyuGoodsSku>> listByGoodsId(@RequestParam("xianyuAccountId") Long accountId,
                                                            @RequestParam("xyGoodsId") String xyGoodsId) {
        try {
            if (!ownsGoods(accountId, xyGoodsId)) {
                return ResultObject.validateFailed("商品不存在或不属于当前账号");
            }
            List<XianyuGoodsSku> skuList = goodsSkuService.listByAccountIdAndXyGoodsId(accountId, xyGoodsId);
            return ResultObject.success(skuList);
        } catch (Exception e) {
            log.error("查询商品SKU列表失败: accountId={}, xyGoodsId={}", accountId, xyGoodsId, e);
            return ResultObject.failed("查询商品SKU列表失败: " + e.getMessage());
        }
    }

    @PostMapping("/detail")
    public ResultObject<Map<String, Object>> skuDetail(@RequestParam("xianyuAccountId") Long accountId,
                                                       @RequestParam("xyGoodsId") String xyGoodsId) {
        try {
            if (!ownsGoods(accountId, xyGoodsId)) {
                return ResultObject.validateFailed("商品不存在或不属于当前账号");
            }
            List<XianyuGoodsSku> skuList = goodsSkuService.listByAccountIdAndXyGoodsId(accountId, xyGoodsId);
            List<XianyuGoodsSkuProperty> propertyList = goodsSkuPropertyService
                    .listByAccountIdAndXyGoodsId(accountId, xyGoodsId);
            Map<String, Object> data = new HashMap<>();
            data.put("skuList", skuList);
            data.put("propertyList", propertyList);
            return ResultObject.success(data);
        } catch (Exception e) {
            log.error("查询商品SKU详情失败: accountId={}, xyGoodsId={}", accountId, xyGoodsId, e);
            return ResultObject.failed("查询商品SKU详情失败: " + e.getMessage());
        }
    }

    private boolean ownsGoods(Long accountId, String xyGoodsId) {
        if (accountId == null || accountId <= 0 || xyGoodsId == null || xyGoodsId.isBlank()
                || accountMapper.selectById(accountId) == null) {
            return false;
        }
        return goodsInfoMapper.selectOne(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<
                com.feijimiao.xianyuassistant.entity.XianyuGoodsInfo>()
                .eq(com.feijimiao.xianyuassistant.entity.XianyuGoodsInfo::getXianyuAccountId, accountId)
                .eq(com.feijimiao.xianyuassistant.entity.XianyuGoodsInfo::getXyGoodId, xyGoodsId)) != null;
    }
}
