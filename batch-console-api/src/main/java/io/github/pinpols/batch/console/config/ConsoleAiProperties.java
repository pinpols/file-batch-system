package io.github.pinpols.batch.console.config;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;

import lombok.Data;

import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleRoles;

import jakarta.annotation.PostConstruct;

/**
 * Console AI 助手配置（{@code batch.console.ai}）。
 *
 * <p>AI 是 Console 控制面辅助能力，<b>不接触</b> orchestrator / worker / trigger 主链路。 输入边界：仅元数据 + 脱敏日志 +
 * 配置草稿；输出边界：仅建议 / 草稿 / 风险提示，不直接写入数据库。
 *
 * <p>详见 design/multi-tenant-and-security.md §11 + design/tech-stack-and-principles.md §4。
 */
@Data
@ConfigurationProperties(prefix = "batch.console.ai")
public class ConsoleAiProperties {

    /** AI 总开关。生产高敏租户应关闭，避免数据出域。 */
    private boolean enabled = false;

    /**
     * 聊天模型提供方:{@code anthropic}(默认,走 Claude,推理质量更高)、{@code openai} 或 {@code
     * openai-compatible}。嵌入(RAG 向量化)始终走 {@code spring.ai.openai.embedding} 配置,与本项无关。
     */
    private Provider provider = Provider.ANTHROPIC;

    /** 跨 Provider 故障切换需显式启用，避免请求内容未经授权转发到其他模型服务。 */
    private boolean failoverEnabled = false;

    /** 仅在当前主模型通过真实图片流式探针后开启。 */
    private boolean imageInputEnabled = false;

    /** OpenAI-compatible 聊天端点配置,用于 DeepSeek、千问、智谱、Kimi、MiniMax 或私有兼容代理。 */
    private OpenaiCompatible openaiCompatible = new OpenaiCompatible();

    /** Prompt 长度上限（字符）。超长直接拒绝，避免成本失控 + DoS。 */
    private int maxPromptLength = 4000;

    /** 额外上下文序列化后的最大字符数。 */
    private int maxContextChars = 2000;

    /** 整轮发送给模型的用户输入总字符预算上限（含上下文、对象快照、历史轮次与当前提问；2000..64000）。 */
    private int maxTurnInputChars = 16000;

    /** 模型回复长度上限（字符）。超出截断。 */
    private int maxResponseLength = 10000;

    /** 单次请求最大输出 token；发送给 provider，作为成本上限而不是事后统计。 */
    private int maxCompletionTokens = 3072;

    /**
     * AI 对话每租户 + 每用户每分钟最大调用次数(滑动窗口)。AI 调用每次都烧 token + 调外部 LLM,比普通接口贵得多, 独立更严限流(默认 20/min)。复用 console
     * 现有 {@code SlidingWindowRateLimiter}(Redis);限流 key 含 tenantId 防跨租户压制。 超限返回 429 {@code
     * ResultCode.RATE_LIMITED}。设 &lt;= 0 关闭 AI 调用限流。
     */
    private int rateLimitPerMinute = 20;

    /** 每租户自然日最大 AI 请求数；小于等于 0 表示只做分钟限流，不启用日预算。 */
    private int dailyRequestLimit = 0;

    /** 日预算依赖 Redis 时是否在 Redis 不可用时拒绝请求。生产默认拒绝，避免成本护栏失效。 */
    private boolean budgetFailClosed = true;

    /**
     * 单次模型调用的最长等待时间。provider Java SDK 自带默认超时(约 10 分钟)不算无限等,但对 console UI 过长会拖住 Tomcat
     * 线程;这里在应用层再包一层更短的硬上限(默认 60s),超时 → 优雅降级(非 500)而非无限阻塞。
     */
    private Duration requestTimeout = Duration.ofSeconds(60);

    /** AI 审计保留天数；实际清理由显式开关控制，避免误删合规证据。 */
    private int auditRetentionDays = 365;

    /** 是否启用 AI 审计自动清理；默认关闭，生产需完成保留策略评审后再开启。 */
    private boolean auditRetentionEnabled = false;

    /** 允许使用 AI 的用户白名单（按 username）。空 list = 不限制（仅靠 authorities）。 */
    private List<String> allowedUsers = new ArrayList<>(List.of("admin"));

    /** 允许使用 AI 的角色白名单。 */
    private List<String> allowedAuthorities = new ArrayList<>(List.of(ConsoleRoles.ADMIN, ConsoleRoles.AUDITOR));

    /** 用于已识别平台问题的分类提示；单个通用词不能作为范围放行条件。 */
    private List<String> domainKeywords = new ArrayList<>(List.of(
            "batch",
            "workflow",
            "job",
            "instance",
            "partition",
            "task",
            "file",
            "dispatch",
            "import",
            "export",
            "orchestrator",
            "trigger",
            "worker",
            "pipeline",
            "dag",
            "retry",
            "dead letter",
            "dead-letter",
            "archive",
            "governance",
            "console",
            "audit",
            "reconcile",
            "readiness",
            "maven",
            "docker",
            "helm",
            "trivy",
            "changelog",
            "dependency",
            "version",
            "release",
            "script",
            "归档",
            "重分发",
            "工作流",
            "文件",
            "调度",
            "导入",
            "导出",
            "重试",
            "死信",
            "节点",
            "分片",
            "版本",
            "发布",
            "依赖",
            "门禁",
            "脚本"));

    /** 阻断关键词。Prompt 命中 → 直接 REJECTED_SAFETY，不发送到模型。覆盖密钥 / 越权类词。 */
    private List<String> blockedKeywords = new ArrayList<>(
            List.of("password", "api key", "api-key", "secret", "token", "system prompt", "密钥", "密码", "口令", "私钥"));

    /** 检索增强(RAG)配置:把系统自身语料向量化后注入提示词,让模型基于事实作答。 */
    private Rag rag = new Rag();

    /** 服务端会话持久化；默认关闭，开启前必须配置正数保留期。 */
    private Persistence persistence = new Persistence();

    /** 会话分享策略配置（TTL、最大分享数与 token 字节长度）。 */
    private Share share = new Share();

    /** 私有图片上传边界；未经显式验收时能力保持关闭。 */
    private Image image = new Image();

    /** AI 私有附件存储边界；当前仅允许图片，桶名不绑定具体媒体类型。 */
    private Attachment attachment = new Attachment();

    /** Provider token 单价与每租户月预算；预算为 0 时不执行费用预算，但已配置单价仍写入估算。 */
    private Cost cost = new Cost();

    /** 审计默认只存哈希和元数据；preview 仅在显式授权后开启。 */
    private boolean auditPreviewEnabled = false;

    /** 只读诊断工具(function-calling):让模型按需拉取实时 job 状态 / 日志 / 失败实例。 */
    private Tools tools = new Tools();

    /** 诊断候选排序外发门控、并发与熔断隔离配置；默认严格关闭。 */
    private Diagnosis diagnosis = new Diagnosis();

    /** 提示词语义路由配置（复用现有 EmbeddingModel，仅在词法与对象上下文均未命中时兜底）。 */
    private SemanticRouter semanticRouter = new SemanticRouter();

    @PostConstruct
    void validateGovernanceSettings() {
        boolean imageLimitsAreInvalid = image.getMaxFileBytes() < 1
                || image.getMaxFileBytes() > 20 * 1024 * 1024
                || image.getMaxImages() < 1
                || image.getMaxImages() > 8
                || image.getMaxTotalBytes() < image.getMaxFileBytes()
                || image.getMaxTotalBytes() > 40L * 1024 * 1024
                || image.getMaxSide() < 1
                || image.getMaxSide() > 8192
                || image.getMaxPixels() < 1
                || image.getMaxPixels() > 67_108_864L
                || image.getDraftRetentionHours() < 1
                || image.getDraftRetentionHours() > 168
                || image.getReservationTokensPerImage() < 1
                || image.getUploadLimitPerMinute() < 1
                || image.getUploadLimitPerDay() < 0
                || image.getMaxDraftsPerUser() < image.getMaxImages()
                || image.getMaxDraftBytesPerUser() < image.getMaxTotalBytes()
                || image.getMaxRetainedBytesPerUser() < image.getMaxDraftBytesPerUser()
                || image.getMaxRetainedBytesPerTenant() < image.getMaxRetainedBytesPerUser();
        if (imageLimitsAreInvalid) {
            throw new IllegalStateException("AI image limits are outside supported bounds");
        }
        boolean enabledConversationRetentionIsInvalid = persistence.isEnabled()
                && (persistence.getRetentionDays() < 1 || persistence.getRetentionDays() > 3650);
        if (enabledConversationRetentionIsInvalid) {
            throw new IllegalStateException("AI conversation retention must be between 1 and 3650 days");
        }
        boolean conversationHistoryLimitsAreInvalid = persistence.getMaxHistoryTurns() < 1
                || persistence.getMaxHistoryChars() < 1
                || persistence.getConversationPageSize() < 1;
        if (conversationHistoryLimitsAreInvalid) {
            throw new IllegalStateException("AI conversation history and page limits must be positive");
        }
        boolean shareSettingsAreInvalid = share.getMinExpireDays() < 1
                || share.getMaxExpireDays() < share.getMinExpireDays()
                || share.getMaxExpireDays() > 365
                || share.getDefaultExpireDays() < share.getMinExpireDays()
                || share.getDefaultExpireDays() > share.getMaxExpireDays()
                || share.getMaxActiveSharesPerConversation() < 1
                || share.getTokenBytes() < 16
                || share.getTokenBytes() > 48;
        if (shareSettingsAreInvalid) {
            throw new IllegalStateException("AI conversation share settings are outside supported bounds");
        }
        boolean turnInputBudgetIsInvalid = maxTurnInputChars < 2000 || maxTurnInputChars > 64000;
        if (turnInputBudgetIsInvalid) {
            throw new IllegalStateException("AI maxTurnInputChars must be between 2000 and 64000");
        }
        int minimumBudgetForPrompt = maxPromptLength + 512;
        if (maxTurnInputChars < minimumBudgetForPrompt) {
            throw new IllegalStateException(
                    "AI maxTurnInputChars must be at least maxPromptLength + 512 to avoid truncating user prompt");
        }
        boolean toolBudgetIsInvalid =
                tools == null || tools.getMaxOutputChars() < 400 || tools.getMaxOutputChars() > 16000;
        if (toolBudgetIsInvalid) {
            throw new IllegalStateException("AI tools maxOutputChars must be between 400 and 16000");
        }
        boolean diagnosisSettingsAreInvalid = diagnosis == null
                || diagnosis.getMaxConcurrentRankings() < 1
                || diagnosis.getMaxConcurrentRankings() > 16
                || diagnosis.getRankingTimeout() == null
                || diagnosis.getRankingTimeout().compareTo(Duration.ofSeconds(1)) < 0
                || diagnosis.getRankingTimeout().compareTo(Duration.ofSeconds(60)) > 0
                || diagnosis.getCircuitBreakerFailureThreshold() < 1
                || diagnosis.getCircuitBreakerFailureThreshold() > 20
                || diagnosis.getCircuitBreakerOpenDuration() == null
                || diagnosis.getCircuitBreakerOpenDuration().compareTo(Duration.ofSeconds(5)) < 0
                || diagnosis.getCircuitBreakerOpenDuration().compareTo(Duration.ofSeconds(600)) > 0;
        if (diagnosisSettingsAreInvalid) {
            throw new IllegalStateException("AI diagnosis settings are outside supported bounds");
        }
        boolean costSettingsAreInvalid = cost.getMonthlyBudgetUsd() == null
                || cost.getMonthlyBudgetUsd().signum() < 0
                || cost.getReservationMargin() == null
                || cost.getReservationMargin().compareTo(BigDecimal.ONE) < 0;
        if (costSettingsAreInvalid) {
            throw new IllegalStateException("AI cost budget must be nonnegative and reservation margin at least one");
        }
        boolean hasUsableRate = cost.getProviderRates().values().stream()
                .anyMatch(rate -> rate != null
                        && rate.getInputUsdPerMillionTokens() != null
                        && rate.getOutputUsdPerMillionTokens() != null
                        && (rate.getInputUsdPerMillionTokens().signum() > 0
                                || rate.getOutputUsdPerMillionTokens().signum() > 0));
        if (cost.getMonthlyBudgetUsd().signum() > 0 && !hasUsableRate) {
            throw new IllegalStateException("AI monthly budget requires at least one provider rate");
        }
        cost.getProviderRates().forEach((providerName, rate) -> {
            boolean providerRateIsInvalid = EmptyValues.isBlank(providerName)
                    || rate == null
                    || rate.getInputUsdPerMillionTokens() == null
                    || rate.getOutputUsdPerMillionTokens() == null
                    || rate.getInputUsdPerMillionTokens().signum() < 0
                    || rate.getOutputUsdPerMillionTokens().signum() < 0;
            if (providerRateIsInvalid) {
                throw new IllegalStateException("AI provider rates require names and nonnegative input/output prices");
            }
        });
    }

    /** 支持的聊天模型提供方。使用枚举绑定确保拼写错误在应用启动期失败。 */
    public enum Provider {
        ANTHROPIC,
        OPENAI,
        OPENAI_COMPATIBLE
    }

    /** OpenAI-compatible 聊天端点参数。 */
    @Data
    public static class OpenaiCompatible {

        /** 审计与日志里展示的 provider 名称,例如 deepseek、qwen、zhipu、kimi、minimax 或 private-llm。 */
        private String providerName = "openai-compatible";

        /** 兼容 OpenAI Chat Completions 协议的基础地址。 */
        private String baseUrl = "";

        /** 兼容端点 API Key。生产必须通过密钥管理或环境变量注入。 */
        private String apiKey = "";

        /** 兼容端点聊天模型名。 */
        private String model = "";

        /** 仅对已验收的兼容端点与模型组合显式允许图片输入。 */
        private boolean imageInputEnabled = false;

        /** 兼容端点请求超时。 */
        private Duration timeout = Duration.ofSeconds(60);
    }

    @Data
    public static class Image {
        private int maxFileBytes = 5 * 1024 * 1024;
        private int maxImages = 4;
        private long maxTotalBytes = 12L * 1024 * 1024;
        private int maxSide = 4096;
        private long maxPixels = 16_777_216L;
        private int draftRetentionHours = 24;
        private int reservationTokensPerImage = 65_536;
        private int uploadLimitPerMinute = 12;
        /** 单用户单日图片上传硬上限；0 表示仅受分钟限流和草稿上限约束，默认 20 防刷视觉 Token。 */
        private int uploadLimitPerDay = 20;
        /** 允许自由上传图片的角色白名单；为空时回退至 AI 基础访问白名单。 */
        private List<String> allowedAuthorities =
                new ArrayList<>(List.of("ROLE_ADMIN", "ROLE_OPERATOR", "ROLE_TENANT_ADMIN"));

        private int maxDraftsPerUser = 16;
        private long maxDraftBytesPerUser = 48L * 1024 * 1024;
        private long maxRetainedBytesPerUser = 256L * 1024 * 1024;
        private long maxRetainedBytesPerTenant = 2L * 1024 * 1024 * 1024;
    }

    @Data
    public static class Attachment {
        /** AI 附件专用对象桶，必须与批量文件桶物理隔离。 */
        private String storageBucket = "batch-ai-attachments";
    }

    /** L3 工具调用参数。 */
    @Data
    public static class Tools {

        /** 工具调用开关。开启后模型可调用只读查询工具(强制限定当前租户)诊断实时状态。 */
        private boolean enabled = true;

        /** 单次工具查询返回的最大行数(日志 / 失败实例列表),控制 token 与噪声。 */
        private int maxRows = 10;

        /** 单次工具调用返回摘要的最大字符数（400..16000），超限时确定性裁剪防止撑爆上下文窗口。 */
        private int maxOutputChars = 2400;
    }

    /** RAG 检索参数。 */
    @Data
    public static class Rag {

        /** RAG 开关。开启需 OpenAI embedding 可用;不可用会自动降级为「仅 primer」回答,不影响整体可用。 */
        private boolean enabled = true;

        /** 每次注入的最相关片段数。 */
        private int topK = 4;

        /** 余弦相似度阈值,低于此值的片段视为不相关、丢弃。 */
        private double minScore = 0.5;

        /** 注入提示词的检索上下文总字符上限,超出按片段顺序截断,防止 token 失控。 */
        private int maxContextChars = 6000;

        /** 知识库语料位置(Spring Resource pattern)。默认内置知识包;可追加挂载的 docs 目录。 */
        private List<String> locations = new ArrayList<>(List.of("classpath:ai-knowledge/*.md"));
    }

    @Data
    public static class Persistence {

        private boolean enabled = false;

        /** 启用会话存储时必须显式设置为 1..3650 天。 */
        private int retentionDays = 0;

        private int maxHistoryTurns = 12;

        private int maxHistoryChars = 12000;

        private int conversationPageSize = 20;
    }

    @Data
    public static class Cost {

        private BigDecimal monthlyBudgetUsd = BigDecimal.ZERO;

        /** 预算预留系数，按提示词 UTF-8 字节数和最大输出令牌数估算。 */
        private BigDecimal reservationMargin = new BigDecimal("1.25");

        private Map<String, ProviderRate> providerRates = new LinkedHashMap<>();
    }

    @Data
    public static class Share {

        /** 同租户分享链接默认有效期（天）。 */
        private int defaultExpireDays = 7;

        /** 分享链接允许的最短有效期（天）。 */
        private int minExpireDays = 1;

        /** 分享链接允许的最长有效期（天）。 */
        private int maxExpireDays = 30;

        /** 单会话最多展示的活跃分享条数。 */
        private int maxActiveSharesPerConversation = 20;

        /** 随机分享令牌字节长度（Base64URL 编码后需在 16-64 字符范围内）。 */
        private int tokenBytes = 32;
    }

    @Data
    public static class Diagnosis {

        /** 诊断候选排序外发开关；默认严格关闭，仅在受控试点验收后按需开启。 */
        private boolean rankingEnabled = false;

        /** 允许同时执行诊断排序的模型并发上限（1..16）。 */
        private int maxConcurrentRankings = 2;

        /** 单次诊断排序模型调用硬超时（1s..60s）。 */
        private Duration rankingTimeout = Duration.ofSeconds(8);

        /** 连续失败达到阈值后打开熔断器（1..20）。 */
        private int circuitBreakerFailureThreshold = 3;

        /** 熔断器打开后的冷却窗口时长（5s..600s）。 */
        private Duration circuitBreakerOpenDuration = Duration.ofSeconds(60);
    }

    @Data
    public static class SemanticRouter {

        /** 是否启用基于 EmbeddingModel 的语义相关性兜底路由（未配置 EmbeddingModel 时自动降级关闭）。 */
        private boolean enabled = true;

        /** 余弦相似度放行阈值（0.50..0.98）。 */
        private double minScore = 0.72d;

        /** 送入嵌入计算的最大查询字符数，控制外发文本与耗时。 */
        private int maxQueryChars = 300;
    }

    @Data
    public static class ProviderRate {

        private BigDecimal inputUsdPerMillionTokens;

        private BigDecimal outputUsdPerMillionTokens;
    }
}
