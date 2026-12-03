package io.github.pinpols.batch.worker.exports.stage.format;

import java.util.List;
import java.util.Map;

import io.github.pinpols.batch.common.dto.WorkerPipelineProgressDto.Milestone;
import io.github.pinpols.batch.common.plugin.ExportDataPlugin;
import io.github.pinpols.batch.common.utils.EmptyValues;

/**
 * 负责导出格式共用的分页执行边界。
 *
 * <p>格式类只负责把一行数据写成目标格式；cursor 续跑、页边界 fsync、checkpoint 推进和进度节流必须由同一个协作者处理。这样做是为了让
 * CSV、Excel、固定宽度和 JSON 在“文件已写入但 report 丢失”后遵守同一套续跑语义，避免某一种格式漏记位点或重复推进。
 */
final class ExportPageGenerationCoordinator {

    private static final int DEFAULT_MAX_PAGES = 100_000;
    private static final int PROGRESS_PUBLISH_EVERY_N_ROWS = 1000;

    private ExportPageGenerationCoordinator() {}

    static long generatePaged(
            ExportFormatContext ctx,
            ExportDataPlugin.DetailPage preFetchedFirstPage,
            FileSync fileSync,
            PageRowWriter rowWriter)
            throws Exception {
        Long batchIdLong;
        if (ctx.batchId() == null) {
            batchIdLong = null;
        } else {
            Object rawBatchId = ctx.batchId();
            String batchIdText = String.valueOf(rawBatchId);
            batchIdLong = Long.valueOf(batchIdText);
        }
        GenerateCheckpoint checkpoint = ctx.checkpoint();
        boolean resuming = checkpoint != null && checkpoint.resuming();
        long recordCount = resuming ? checkpoint.resumeRecordCount() : 0L;
        if (ctx.maxRows() > 0 && recordCount > ctx.maxRows()) {
            throw new ExportRowLimitExceededException(recordCount, ctx.maxRows());
        }
        ExportDataPlugin.DetailPage page;
        if (resuming) {
            page = ctx.dataPlugin()
                    .loadDetailPage(ctx.dataCtx(), batchIdLong, ctx.pageSize(), checkpoint.resumeCursor());
        } else {
            page = preFetchedFirstPage != null
                    ? preFetchedFirstPage
                    : ctx.dataPlugin().loadDetailPage(ctx.dataCtx(), batchIdLong, ctx.pageSize(), null);
        }
        int pageNo = 0;
        while (page != null) {
            List<Map<String, Object>> details = page.rows();
            if (EmptyValues.isEmpty(details)) {
                break;
            }
            Object cursor = page.nextCursor();
            recordCount = writeAndCheckpointPage(ctx, fileSync, rowWriter, details, cursor, recordCount);
            if (cursor == null) {
                break;
            }
            pageNo++;
            validatePageLimit(pageNo);
            page = ctx.dataPlugin().loadDetailPage(ctx.dataCtx(), batchIdLong, ctx.pageSize(), cursor);
        }
        // 最后一页可能不足节流阈值，终态仍需上报准确计数。
        publishProgress(ctx, recordCount);
        return recordCount;
    }

    private static long writeAndCheckpointPage(
            ExportFormatContext ctx,
            FileSync fileSync,
            PageRowWriter rowWriter,
            List<Map<String, Object>> details,
            Object cursor,
            long pageStartCount)
            throws Exception {
        long recordCount = writePageRows(ctx, rowWriter, details, pageStartCount);
        checkpointPage(ctx, fileSync, cursor, pageStartCount, recordCount);
        return recordCount;
    }

    private static void validatePageLimit(int pageNo) {
        if (pageNo >= DEFAULT_MAX_PAGES) {
            throw new IllegalStateException("export page iteration exceeded MAX_PAGES="
                    + DEFAULT_MAX_PAGES
                    + "; data plugin likely returning stale cursor");
        }
    }

    private static long writePageRows(
            ExportFormatContext ctx, PageRowWriter rowWriter, List<Map<String, Object>> details, long recordCount)
            throws Exception {
        for (Map<String, Object> detail : details) {
            if (ctx.maxRows() > 0 && recordCount >= ctx.maxRows()) {
                throw new ExportRowLimitExceededException(recordCount + 1, ctx.maxRows());
            }
            rowWriter.writeRow(ctx.batch(), detail, recordCount);
            recordCount++;
            if (recordCount % PROGRESS_PUBLISH_EVERY_N_ROWS == 0) {
                publishProgress(ctx, recordCount);
            }
        }
        return recordCount;
    }

    private static void checkpointPage(
            ExportFormatContext ctx, FileSync fileSync, Object cursor, long pageStartCount, long recordCount)
            throws Exception {
        // 终页不记 null cursor；下一次续跑必须从最后一个有效页边界开始，避免重复写整份文件。
        GenerateCheckpoint checkpoint = ctx.checkpoint();
        boolean checkpointCanResumeWithFileCursor = checkpoint != null && fileSync != null && cursor != null;
        if (checkpointCanResumeWithFileCursor) {
            boolean reportSync = ctx.progressRegistry() != null
                    && recordCount / PROGRESS_PUBLISH_EVERY_N_ROWS > pageStartCount / PROGRESS_PUBLISH_EVERY_N_ROWS;
            if (reportSync) {
                ctx.progressRegistry().publish(ctx.jobContext(), "GENERATE", recordCount, null, Milestone.SYNCING_FILE);
            }
            long byteOffset = fileSync.flushAndSync();
            checkpoint.advance(byteOffset, cursor, recordCount);
            if (reportSync) {
                publishProgress(ctx, recordCount);
            }
        }
    }

    private static void publishProgress(ExportFormatContext ctx, long recordCount) {
        if (ctx.progressRegistry() != null) {
            ctx.progressRegistry().publish(ctx.jobContext(), "GENERATE", recordCount, null);
        }
    }

    @FunctionalInterface
    interface FileSync {
        long flushAndSync() throws Exception;
    }

    @FunctionalInterface
    interface PageRowWriter {
        void writeRow(Map<String, Object> batch, Map<String, Object> detail, long rowIndex) throws Exception;
    }
}
