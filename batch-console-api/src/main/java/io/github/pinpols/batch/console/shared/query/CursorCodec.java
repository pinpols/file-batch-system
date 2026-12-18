package io.github.pinpols.batch.console.shared.query;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Collections;
import java.util.Map;

import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.JsonUtils;

/**
 * Cursor token 编解码工具 — ADR-031。
 *
 * <p>形态:{@code base64(JSON({"id":123, "createdAt":"2026-..."}))}。
 *
 * <ul>
 *   <li>不透明:用户不解读,FE 拿到原样回传
 *   <li>版本兼容:JSON 字段加减不破坏旧 token(decode 缺字段 → null,业务侧处理)
 *   <li>解码容错:无效 base64 / 损坏 JSON → 返回 empty map；调用方须按自己的分页契约决定拒绝或回退
 * </ul>
 *
 * <p><b>安全</b>:cursor 是用户可控输入,SQL 必须保证 tenant_id / 权限谓词在 cursor 谓词之前,绝不能让 cursor 解码出的 id 影响租户隔离。
 */
@SuppressWarnings("java:S2583")
public final class CursorCodec {

    private CursorCodec() {}

    /** 把排序键 map 编码成 base64(JSON) token。空 map 返回 null。 */
    public static String encode(Map<String, Object> sortKey) {
        if (EmptyValues.isEmpty(sortKey)) {
            return null;
        }
        String json = JsonUtils.toJson(sortKey);
        Base64.Encoder urlEncoder = Base64.getUrlEncoder();
        Base64.Encoder encoderWithoutPadding = urlEncoder.withoutPadding();
        byte[] jsonBytes = json.getBytes(StandardCharsets.UTF_8);
        return encoderWithoutPadding.encodeToString(jsonBytes);
    }

    /**
     * 解码 token。任何失败(null / blank / 非 base64 / 非 JSON / 非对象)都返回 empty map。
     *
     * <p>empty map 本身不保证 SQL 返回空列表；调用方不得将损坏 token 静默解释为有效首页游标。
     */
    public static Map<String, Object> decode(String token) {
        if (EmptyValues.isBlank(token)) {
            return Collections.emptyMap();
        }
        try {
            byte[] bytes = Base64.getUrlDecoder().decode(token);
            String json = new String(bytes, StandardCharsets.UTF_8);
            Map<?, ?> raw = JsonUtils.fromJson(json, Map.class);
            if (raw == null) return Collections.emptyMap();
            // 强转 Map<String, Object>;Jackson 反序列化 JSON 对象的 key 永远是 String
            @SuppressWarnings("unchecked")
            Map<String, Object> typed = (Map<String, Object>) raw;
            return typed;
        } catch (RuntimeException ex) {
            // base64 / JSON 解码异常,以及任何 cursor 损坏情况统一安全降级
            SwallowedExceptionLogger.info(CursorCodec.class, "catch:decode-cursor", ex);
            return Collections.emptyMap();
        }
    }
}
