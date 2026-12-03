package io.github.pinpols.batch.console.infrastructure.cron;

import java.text.ParseException;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.TimeZone;

import org.quartz.CronExpression;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.config.BatchTimezoneProvider;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.application.contract.response.CronPreviewResponse;
import io.github.pinpols.batch.console.domain.observability.application.CronPreviewService;

@Service
@RequiredArgsConstructor
public class QuartzCronPreviewService implements CronPreviewService {

    private static final int MAX_COUNT = 20;
    private static final int DEFAULT_COUNT = 3;

    private final BatchTimezoneProvider timezoneProvider;
    private final BatchDateTimeSupport dateTimeSupport;

    @Override
    public CronPreviewResponse preview(String expression, Integer count) {
        int previewCount;
        if (count == null) {
            previewCount = DEFAULT_COUNT;
        } else {
            int countAtMaximum = Math.min(count, MAX_COUNT);
            previewCount = Math.max(1, countAtMaximum);
        }
        String trimmed = expression == null ? "" : expression.trim();
        if (EmptyValues.isEmpty(trimmed)) {
            throw BizException.of(
                    ResultCode.INVALID_ARGUMENT, ResultCode.INVALID_ARGUMENT.detailKey(), "expr is required");
        }
        CronExpression cron;
        try {
            cron = new CronExpression(trimmed);
        } catch (ParseException e) {
            return new CronPreviewResponse(trimmed, false, e.getMessage(), List.of(), null);
        }
        cron.setTimeZone(TimeZone.getTimeZone(timezoneProvider.defaultZone()));

        List<String> next = nextFireTimes(cron, previewCount);
        return new CronPreviewResponse(
                trimmed, true, null, next, timezoneProvider.defaultZone().getId());
    }

    private List<String> nextFireTimes(CronExpression cron, int previewCount) {
        List<String> next = new ArrayList<>(previewCount);
        // 当前时刻走统一入口 BatchDateTimeSupport.nowInstant()(coding-conventions §20.1 禁止业务代码直接用
        // Instant.now());Quartz 的 CronExpression 只接受 java.util.Date,故在边界用 Date.from 桥接,
        // 循环内统一按 Instant 计算,结果也是 ISO-8601 Instant 字符串。
        Date cursor = Date.from(dateTimeSupport.nowInstant());
        for (int i = 0; i < previewCount; i++) {
            Date fireTime = cron.getNextValidTimeAfter(cursor);
            if (fireTime == null) break;
            next.add(fireTime.toInstant().toString());
            cursor = fireTime;
        }
        return next;
    }
}
