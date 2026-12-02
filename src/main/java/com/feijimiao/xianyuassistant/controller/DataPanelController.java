package com.feijimiao.xianyuassistant.controller;

import com.feijimiao.xianyuassistant.cache.CacheService;
import com.feijimiao.xianyuassistant.common.ResultObject;
import com.feijimiao.xianyuassistant.controller.dto.DataPanelStatsRespDTO;
import com.feijimiao.xianyuassistant.controller.dto.DataPanelTrendRespDTO;
import com.feijimiao.xianyuassistant.controller.dto.SalesRevenueRespDTO;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsAutoReplyRecordMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsOrderMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.IsoFields;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

@Slf4j
@RestController
@RequestMapping("/api/data-panel")
@CrossOrigin(origins = "*")
public class DataPanelController {

    @Autowired
    private XianyuGoodsOrderMapper orderMapper;

    @Autowired
    private XianyuGoodsAutoReplyRecordMapper replyRecordMapper;

    @Autowired
    private CacheService cacheService;

    @Autowired
    private com.feijimiao.xianyuassistant.mapper.XianyuAccountMapper accountMapper;

    private static final long CACHE_TTL_MINUTES = 30;

    @PostMapping("/stats")
    public ResultObject<DataPanelStatsRespDTO> getDataPanelStats(@RequestBody(required = false) StatsReq req) {
        try {
            Long accountId = req == null ? null : req.getXianyuAccountId();
            if (!accountExistsOrAll(accountId)) {
                return ResultObject.validateFailed("闲鱼账号不存在");
            }
            String date;
            if (req != null && req.getDate() != null && !req.getDate().isEmpty()) {
                date = req.getDate();
            } else {
                date = LocalDate.now().minusDays(1).format(DateTimeFormatter.ISO_LOCAL_DATE);
            }

            boolean isToday = date.equals(LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE));
            String cacheKey = "dataPanelStats:" + accountCachePart(accountId) + ":" + date;

            if (!isToday) {
                DataPanelStatsRespDTO cached = cacheService.get(cacheKey, DataPanelStatsRespDTO.class);
                if (cached != null) {
                    return ResultObject.success(cached);
                }
            }

            DataPanelStatsRespDTO respDTO = new DataPanelStatsRespDTO();
            respDTO.setOrderCount(orderMapper.countOrdersByDate(date, accountId));
            respDTO.setDeliverySuccessCount(orderMapper.countDeliverySuccessByDate(date, accountId));
            respDTO.setDeliveryFailCount(orderMapper.countDeliveryFailByDate(date, accountId));
            respDTO.setAiReplyCount(replyRecordMapper.countAiRepliesByDate(date, accountId));
            respDTO.setHasData(orderMapper.countAllOrders(accountId) > 0 || replyRecordMapper.countAllReplies(accountId) > 0);

            if (!isToday) {
                cacheService.put(cacheKey, respDTO, CACHE_TTL_MINUTES, TimeUnit.MINUTES);
            }

            return ResultObject.success(respDTO);
        } catch (Exception e) {
            log.error("获取数据面板统计失败", e);
            return ResultObject.failed("获取数据面板统计失败: " + e.getMessage());
        }
    }

    @PostMapping("/trend")
    public ResultObject<DataPanelTrendRespDTO> getDataPanelTrend(@RequestBody(required = false) TrendReq req) {
        try {
            Long accountId = req == null ? null : req.getXianyuAccountId();
            if (!accountExistsOrAll(accountId)) {
                return ResultObject.validateFailed("闲鱼账号不存在");
            }
            String cacheKey = "dataPanelTrend:" + accountCachePart(accountId) + ":" + LocalDate.now();
            DataPanelTrendRespDTO cached = cacheService.get(cacheKey, DataPanelTrendRespDTO.class);
            if (cached != null) {
                return ResultObject.success(cached);
            }

            DataPanelTrendRespDTO respDTO = new DataPanelTrendRespDTO();
            List<String> dates = new ArrayList<>();
            List<Integer> deliverySuccess = new ArrayList<>();
            List<Integer> deliveryFail = new ArrayList<>();
            List<Integer> aiReplies = new ArrayList<>();

            LocalDate today = LocalDate.now();
            DateTimeFormatter fmt = DateTimeFormatter.ISO_LOCAL_DATE;

            for (int i = 7; i >= 1; i--) {
                LocalDate d = today.minusDays(i);
                String dateStr = d.format(fmt);
                dates.add(d.getMonthValue() + "/" + d.getDayOfMonth());
                deliverySuccess.add(orderMapper.countDeliverySuccessByDate(dateStr, accountId));
                deliveryFail.add(orderMapper.countDeliveryFailByDate(dateStr, accountId));
                aiReplies.add(replyRecordMapper.countAiRepliesByDate(dateStr, accountId));
            }

            respDTO.setDates(dates);
            respDTO.setDeliverySuccess(deliverySuccess);
            respDTO.setDeliveryFail(deliveryFail);
            respDTO.setAiReplies(aiReplies);

            cacheService.put(cacheKey, respDTO, 10, TimeUnit.MINUTES);

            return ResultObject.success(respDTO);
        } catch (Exception e) {
            log.error("获取数据面板趋势失败", e);
            return ResultObject.failed("获取数据面板趋势失败: " + e.getMessage());
        }
    }

    @GetMapping("/realtimeRevenue")
    public ResultObject<Double> getRealtimeRevenue(@RequestParam(required = false) Long xianyuAccountId) {
        try {
            if (!accountExistsOrAll(xianyuAccountId)) {
                return ResultObject.validateFailed("闲鱼账号不存在");
            }
            double amount = orderMapper.sumDeliverySuccessAmount(xianyuAccountId);
            return ResultObject.success(amount);
        } catch (Exception e) {
            log.error("获取实时销售额失败", e);
            return ResultObject.failed("获取实时销售额失败: " + e.getMessage());
        }
    }

    @lombok.Data
    public static class StatsReq {
        private String date;
        private Long xianyuAccountId;
    }

    @lombok.Data
    public static class TrendReq {
        private Long xianyuAccountId;
    }

    @PostMapping("/salesRevenue")
    public ResultObject<SalesRevenueRespDTO> getSalesRevenue(@RequestBody SalesRevenueReq req) {
        try {
            if (!accountExistsOrAll(req.getXianyuAccountId())) {
                return ResultObject.validateFailed("闲鱼账号不存在");
            }
            String dimension = req.getDimension() != null ? req.getDimension() : "day";
            String startDateStr = req.getStartDate();
            String endDateStr = req.getEndDate();

            LocalDate endDate;
            LocalDate startDate;
            DateTimeFormatter fmt = DateTimeFormatter.ISO_LOCAL_DATE;

            if (endDateStr != null && !endDateStr.isEmpty()) {
                endDate = LocalDate.parse(endDateStr, fmt);
            } else {
                endDate = LocalDate.now();
            }

            if (startDateStr != null && !startDateStr.isEmpty()) {
                startDate = LocalDate.parse(startDateStr, fmt);
            } else {
                startDate = endDate.minusDays(9);
            }

            if (startDate.isAfter(endDate)) {
                return ResultObject.validateFailed("开始日期不能晚于结束日期");
            }
            if (ChronoUnit.DAYS.between(startDate, endDate) > 366) {
                return ResultObject.validateFailed("日期跨度不能超过366天");
            }

            boolean isToday = !endDate.isBefore(LocalDate.now());
            String cacheKey = "salesRevenue:" + accountCachePart(req.getXianyuAccountId()) + ":"
                    + dimension + ":" + startDate + ":" + endDate;

            if (!isToday) {
                SalesRevenueRespDTO cached = cacheService.get(cacheKey, SalesRevenueRespDTO.class);
                if (cached != null) {
                    log.debug("销售额趋势命中缓存: {}", cacheKey);
                    return ResultObject.success(cached);
                }
            }

            SalesRevenueRespDTO respDTO = new SalesRevenueRespDTO();
            List<String> labels = new ArrayList<>();
            List<Double> values = new ArrayList<>();

            switch (dimension) {
                case "week":
                    buildWeeklyData(startDate, endDate, labels, values, req.getXianyuAccountId());
                    break;
                case "month":
                    buildMonthlyData(startDate, endDate, labels, values, req.getXianyuAccountId());
                    break;
                case "quarter":
                    buildQuarterlyData(startDate, endDate, labels, values, req.getXianyuAccountId());
                    break;
                default:
                    buildDailyData(startDate, endDate, labels, values, req.getXianyuAccountId());
                    break;
            }

            respDTO.setLabels(labels);
            respDTO.setValues(values);

            if (!isToday) {
                cacheService.put(cacheKey, respDTO, CACHE_TTL_MINUTES, TimeUnit.MINUTES);
            }

            return ResultObject.success(respDTO);
        } catch (Exception e) {
            log.error("获取销售额趋势失败", e);
            return ResultObject.failed("获取销售额趋势失败: " + e.getMessage());
        }
    }

    private void buildDailyData(LocalDate startDate, LocalDate endDate, List<String> labels, List<Double> values,
                                Long accountId) {
        DateTimeFormatter fmt = DateTimeFormatter.ISO_LOCAL_DATE;
        DateTimeFormatter labelFmt = DateTimeFormatter.ofPattern("M/d");
        for (LocalDate d = startDate; !d.isAfter(endDate); d = d.plusDays(1)) {
            labels.add(d.format(labelFmt));
            values.add(orderMapper.sumDeliverySuccessAmountByDate(d.format(fmt), accountId));
        }
    }

    private void buildWeeklyData(LocalDate startDate, LocalDate endDate, List<String> labels, List<Double> values,
                                 Long accountId) {
        DateTimeFormatter fmt = DateTimeFormatter.ISO_LOCAL_DATE;
        LocalDate weekStart = startDate;
        int weekNum = 1;
        while (!weekStart.isAfter(endDate)) {
            LocalDate weekEnd = weekStart.plusDays(6);
            if (weekEnd.isAfter(endDate)) weekEnd = endDate;
            labels.add("第" + weekNum + "周");
            values.add(orderMapper.sumDeliverySuccessAmountByDateRange(
                    weekStart.format(fmt), weekEnd.format(fmt), accountId));
            weekStart = weekEnd.plusDays(1);
            weekNum++;
        }
    }

    private void buildMonthlyData(LocalDate startDate, LocalDate endDate, List<String> labels, List<Double> values,
                                  Long accountId) {
        DateTimeFormatter fmt = DateTimeFormatter.ISO_LOCAL_DATE;
        LocalDate monthStart = startDate.withDayOfMonth(1);
        while (!monthStart.isAfter(endDate)) {
            LocalDate monthEnd = monthStart.plusMonths(1).minusDays(1);
            if (monthEnd.isAfter(endDate)) monthEnd = endDate;
            if (monthStart.isBefore(startDate)) monthStart = startDate;
            labels.add(monthStart.getYear() + "/" + monthStart.getMonthValue());
            values.add(orderMapper.sumDeliverySuccessAmountByDateRange(
                    monthStart.format(fmt), monthEnd.format(fmt), accountId));
            monthStart = monthStart.plusMonths(1).withDayOfMonth(1);
        }
    }

    private void buildQuarterlyData(LocalDate startDate, LocalDate endDate, List<String> labels, List<Double> values,
                                    Long accountId) {
        DateTimeFormatter fmt = DateTimeFormatter.ISO_LOCAL_DATE;
        int startQuarter = (startDate.getMonthValue() - 1) / 3 + 1;
        LocalDate quarterStart = startDate.withMonth((startQuarter - 1) * 3 + 1).withDayOfMonth(1);
        while (!quarterStart.isAfter(endDate)) {
            int quarter = (quarterStart.getMonthValue() - 1) / 3 + 1;
            LocalDate quarterEnd = quarterStart.plusMonths(3).minusDays(1);
            if (quarterEnd.isAfter(endDate)) quarterEnd = endDate;
            LocalDate actualStart = quarterStart.isBefore(startDate) ? startDate : quarterStart;
            labels.add(quarterStart.getYear() + "Q" + quarter);
            values.add(orderMapper.sumDeliverySuccessAmountByDateRange(
                    actualStart.format(fmt), quarterEnd.format(fmt), accountId));
            quarterStart = quarterStart.plusMonths(3);
        }
    }

    @lombok.Data
    public static class SalesRevenueReq {
        private String dimension;
        private String startDate;
        private String endDate;
        private Long xianyuAccountId;
    }

    private boolean accountExistsOrAll(Long accountId) {
        return accountId == null || (accountId > 0 && accountMapper.selectById(accountId) != null);
    }

    private String accountCachePart(Long accountId) {
        return accountId == null ? "all" : accountId.toString();
    }
}
