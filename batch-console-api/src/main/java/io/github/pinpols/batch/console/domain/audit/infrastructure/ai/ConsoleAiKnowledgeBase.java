package io.github.pinpols.batch.console.domain.audit.infrastructure.ai;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.config.ConsoleAiProperties;
import io.github.pinpols.batch.console.domain.audit.service.ConsoleAiRetrievalPolicy;

/**
 * Console AI 检索增强(RAG)知识库:把系统自身的权威语料(概念 / 状态机 / 错误码 / 故障处理 / 运维)切片检索,
 * 提问时注入最相关片段,让托管模型基于系统事实作答而非泛化幻觉。
 *
 * <p>双模式检索策略:
 * <ul>
 *   <li>优先路径:当 {@link EmbeddingModel} 可用时,使用向量嵌入 + 进程内余弦相似度检索;</li>
 *   <li>零依赖兜底:当使用 {@code openai-compatible} 等未装配嵌入模型的场景(或嵌入调用异常)时,
 *       自动降级为基于 Markdown 章节切片的词法相关性检索(中英文词项 + CJK 二元组 + 标题加权),
 *       确保内置权威知识包在所有部署形态下持续生效。</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ConsoleAiKnowledgeBase {

    /** 词法兜底检索的最低相关性阈值(与向量余弦 minScore 独立,避免中文长问句误过滤)。 */
    private static final double LEXICAL_MIN_SCORE = 0.08;

    /** 单段章节字符上限,超长章节按段落二次切分以适配上下文预算。 */
    private static final int MAX_SECTION_CHARS = 1800;

    private static final Pattern ASCII_TERM_PATTERN = Pattern.compile("[a-z0-9][a-z0-9_.-]{1,40}");
    private static final Pattern CJK_RUN_PATTERN = Pattern.compile("[\\u4e00-\\u9fff]{2,}");
    private static final Pattern H2_SPLIT_PATTERN = Pattern.compile("(?m)(?=^##\\s+)");
    private static final Pattern SAFE_SOURCE_NAME_PATTERN = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{0,127}\\.md$");

    /** 仅对平台级角色（ROLE_ADMIN / ROLE_AUDITOR）开放检索的平台运维与工程治理语料。 */
    private static final Set<String> PLATFORM_ONLY_SOURCES =
            Set.of("07-cluster-stuck.md", "10-engineering-governance.md");

    private final ObjectProvider<EmbeddingModel> embeddingModelProvider;
    private final ConsoleAiProperties properties;
    private final ResourcePatternResolver resourceResolver = new PathMatchingResourcePatternResolver();

    private final Object indexLock = new Object();
    private final Object lexicalLock = new Object();
    private final AtomicReference<List<Chunk>> index = new AtomicReference<>();
    private final AtomicReference<List<LexicalSection>> lexicalIndex = new AtomicReference<>();

    /** RRF 融合平滑常数（行业通用值 60），平衡向量语义与词法精确命中排名。 */
    private static final double RRF_K = 60.0;

    /** 页面/技能上下文提示对相关知识片段的轻量加权上限。 */
    private static final double CONTEXT_HINT_BOOST = 0.12;

    /** 检索与 query 最相关的若干片段(已按相关度降序、过滤低于阈值、截断到 topK)。RAG 关闭时返回空。 */
    public List<Snippet> retrieve(String query) {
        return retrieve(query, null);
    }

    /** 按检索路由决策执行知识检索；当决策要求跳过时直接返回空，确保零 EmbeddingModel 向量出站请求。 */
    public List<Snippet> retrieve(
            String query, String contextHint, ConsoleAiRetrievalPolicy.RetrievalDecision decision) {
        return retrieve(query, contextHint, decision, true);
    }

    /** 按检索路由决策与角色权限执行知识检索；普通租户角色自动排除平台运维/治理类知识文档。 */
    public List<Snippet> retrieve(
            String query,
            String contextHint,
            ConsoleAiRetrievalPolicy.RetrievalDecision decision,
            boolean allowPlatformKnowledge) {
        if (decision != null && !decision.shouldRetrieve()) {
            return List.of();
        }
        return retrieve(query, contextHint, allowPlatformKnowledge);
    }

    /**
     * 结合可选上下文提示（如页面类型、命中技能）检索最相关知识片段。
     * 当 EmbeddingModel 可用时执行向量 + 词法 RRF 混合检索，兼顾语义理解与精确错误码/表名命中。
     */
    public List<Snippet> retrieve(String query, String contextHint) {
        return retrieve(query, contextHint, true);
    }

    private List<Snippet> retrieve(String query, String contextHint, boolean allowPlatformKnowledge) {
        ConsoleAiProperties.Rag rag = properties.getRag();
        boolean knowledgeRetrievalIsUnavailable = !rag.isEnabled() || EmptyValues.isBlank(query);
        if (knowledgeRetrievalIsUnavailable) {
            return List.of();
        }
        int limit = Math.max(rag.getTopK(), 1);
        List<Snippet> lexicalHits = retrieveByLexical(query, contextHint, rag, limit * 2, allowPlatformKnowledge);
        EmbeddingModel model = embeddingModelProvider.getIfAvailable();
        if (model != null) {
            List<Snippet> vectorHits = retrieveByVector(query, model, rag, limit * 2, allowPlatformKnowledge);
            if (vectorHits != null) {
                return fuseHybrid(vectorHits, lexicalHits, limit);
            }
        }
        return lexicalHits.size() <= limit ? lexicalHits : lexicalHits.subList(0, limit);
    }

    static boolean isSourceAllowed(String source, boolean allowPlatformKnowledge) {
        return allowPlatformKnowledge || !PLATFORM_ONLY_SOURCES.contains(source);
    }

    private List<Snippet> fuseHybrid(List<Snippet> vectorHits, List<Snippet> lexicalHits, int limit) {
        if (EmptyValues.isEmpty(lexicalHits)) {
            return vectorHits.size() <= limit ? vectorHits : vectorHits.subList(0, limit);
        }
        if (EmptyValues.isEmpty(vectorHits)) {
            return lexicalHits.size() <= limit ? lexicalHits : lexicalHits.subList(0, limit);
        }
        Map<String, Double> fusedScores = new HashMap<>();
        Map<String, Snippet> snippetByKey = new HashMap<>();
        accumulateRrf(vectorHits, fusedScores, snippetByKey);
        accumulateRrf(lexicalHits, fusedScores, snippetByKey);
        return fusedScores.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue(Comparator.reverseOrder()))
                .limit(limit)
                .map(entry -> {
                    Snippet base = snippetByKey.get(entry.getKey());
                    return new Snippet(base.source(), base.text(), entry.getValue());
                })
                .toList();
    }

    private static void accumulateRrf(
            List<Snippet> hits, Map<String, Double> fusedScores, Map<String, Snippet> snippetByKey) {
        for (int rank = 0; rank < hits.size(); rank++) {
            Snippet hit = hits.get(rank);
            String key = hit.source() + "\u0000" + hit.text();
            double contribution = 1.0 / (RRF_K + rank + 1.0);
            fusedScores.merge(key, contribution, Double::sum);
            snippetByKey.putIfAbsent(key, hit);
        }
    }

    private List<Snippet> retrieveByVector(
            String query,
            EmbeddingModel model,
            ConsoleAiProperties.Rag rag,
            int candidateLimit,
            boolean allowPlatformKnowledge) {
        List<Chunk> chunks = ensureIndex(model);
        if (chunks.isEmpty()) {
            return null;
        }
        float[] queryVector;
        try {
            queryVector = model.embed(query);
        } catch (RuntimeException ex) {
            SwallowedExceptionLogger.info(ConsoleAiKnowledgeBase.class, "catch:embed-query-failed", ex);
            return null;
        }
        return chunks.stream()
                .filter(chunk -> isSourceAllowed(chunk.source(), allowPlatformKnowledge))
                .map(chunk -> {
                    String source = chunk.source();
                    String text = chunk.text();
                    float[] chunkVector = chunk.vector();
                    double similarity = VectorSimilarity.cosine(queryVector, chunkVector);
                    return new Snippet(source, text, similarity);
                })
                .filter(snippet -> snippet.score() >= rag.getMinScore())
                .sorted(Comparator.comparingDouble(Snippet::score).reversed())
                .limit(Math.max(candidateLimit, 1))
                .toList();
    }

    private List<Snippet> retrieveByLexical(
            String query,
            String contextHint,
            ConsoleAiProperties.Rag rag,
            int candidateLimit,
            boolean allowPlatformKnowledge) {
        List<LexicalSection> sections = ensureLexicalIndex();
        if (EmptyValues.isEmpty(sections)) {
            return List.of();
        }
        Map<String, Double> queryTerms = extractWeightedTerms(query);
        if (EmptyValues.isEmpty(queryTerms)) {
            return List.of();
        }
        double totalQueryWeight =
                queryTerms.values().stream().mapToDouble(Double::doubleValue).sum();
        if (totalQueryWeight <= 0) {
            return List.of();
        }
        Map<String, Double> hintTerms = EmptyValues.hasText(contextHint) ? extractWeightedTerms(contextHint) : Map.of();
        int limit = Math.max(candidateLimit, 1);
        return sections.stream()
                .filter(section -> isSourceAllowed(section.source(), allowPlatformKnowledge))
                .map(section -> {
                    double baseScore = scoreLexical(section, queryTerms, totalQueryWeight);
                    double boostedScore = baseScore >= LEXICAL_MIN_SCORE && EmptyValues.isNotEmpty(hintTerms)
                            ? baseScore + scoreContextHintBoost(section, hintTerms)
                            : baseScore;
                    return new Snippet(section.source(), section.text(), boostedScore);
                })
                .filter(snippet -> snippet.score() >= LEXICAL_MIN_SCORE)
                .sorted(Comparator.comparingDouble(Snippet::score).reversed())
                .limit(limit)
                .toList();
    }

    private static double scoreContextHintBoost(LexicalSection section, Map<String, Double> hintTerms) {
        String sourceLower = section.source().toLowerCase(Locale.ROOT);
        int matched = 0;
        for (String term : hintTerms.keySet()) {
            if (term.length() >= 3
                    && (sourceLower.contains(term) || section.headingTerms().contains(term))) {
                matched++;
            }
        }
        if (matched == 0) {
            return 0.0;
        }
        return Math.min(CONTEXT_HINT_BOOST, matched * 0.04);
    }

    private List<Chunk> ensureIndex(EmbeddingModel model) {
        List<Chunk> local = index.get();
        if (local != null) {
            return local;
        }
        synchronized (indexLock) {
            local = index.get();
            if (local == null) {
                local = buildIndex(model);
                index.set(local);
            }
            return local;
        }
    }

    private List<Chunk> buildIndex(EmbeddingModel model) {
        List<Document> documents = loadAndSplit();
        if (documents.isEmpty()) {
            log.warn(
                    "console AI RAG: no knowledge documents found under {}",
                    properties.getRag().getLocations());
            return List.of();
        }
        List<String> texts = documents.stream().map(Document::getText).toList();
        List<float[]> vectors;
        try {
            vectors = model.embed(texts);
        } catch (RuntimeException ex) {
            SwallowedExceptionLogger.info(ConsoleAiKnowledgeBase.class, "catch:embed-corpus-failed", ex);
            return List.of();
        }
        List<Chunk> chunks = new ArrayList<>(documents.size());
        for (int i = 0; i < documents.size() && i < vectors.size(); i++) {
            Object source = documents.get(i).getMetadata().get("source");
            String chunkSource = source == null ? "knowledge" : source.toString();
            chunks.add(new Chunk(chunkSource, texts.get(i), vectors.get(i)));
        }
        log.info(
                "console AI RAG: vector knowledge base built, {} chunk(s) from {} location(s)",
                chunks.size(),
                properties.getRag().getLocations().size());
        return List.copyOf(chunks);
    }

    private List<LexicalSection> ensureLexicalIndex() {
        List<LexicalSection> local = lexicalIndex.get();
        if (local != null) {
            return local;
        }
        synchronized (lexicalLock) {
            local = lexicalIndex.get();
            if (local == null) {
                local = buildLexicalIndex();
                lexicalIndex.set(local);
            }
            return local;
        }
    }

    private List<LexicalSection> buildLexicalIndex() {
        List<LexicalSection> sections = new ArrayList<>();
        for (String location : properties.getRag().getLocations()) {
            for (Resource resource : resolve(location)) {
                String text = read(resource);
                if (EmptyValues.isBlank(text)) {
                    continue;
                }
                String source = resource.getFilename() == null ? location : resource.getFilename();
                sections.addAll(splitMarkdownSections(source, text));
            }
        }
        log.info(
                "console AI RAG: lexical knowledge fallback built, {} section(s) from {} location(s)",
                sections.size(),
                properties.getRag().getLocations().size());
        return List.copyOf(sections);
    }

    private static List<LexicalSection> splitMarkdownSections(String source, String raw) {
        String normalized = raw.replace("\r\n", "\n").trim();
        if (EmptyValues.isEmpty(normalized)) {
            return List.of();
        }
        String docTitle = extractFirstHeading(normalized);
        String[] parts = H2_SPLIT_PATTERN.split(normalized);
        List<LexicalSection> results = new ArrayList<>();
        for (String part : parts) {
            String trimmed = part.trim();
            if (EmptyValues.isEmpty(trimmed)) {
                continue;
            }
            String enriched =
                    (!trimmed.startsWith("# ") && !EmptyValues.isEmpty(docTitle)) ? docTitle + "\n" + trimmed : trimmed;
            if (enriched.length() <= MAX_SECTION_CHARS) {
                results.add(buildLexicalSection(source, docTitle, enriched));
            } else {
                for (String sub : splitOversizedSection(enriched)) {
                    results.add(buildLexicalSection(source, docTitle, sub));
                }
            }
        }
        return results;
    }

    private static List<String> splitOversizedSection(String section) {
        String[] paragraphs = section.split("\n{2,}");
        List<String> pieces = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String paragraph : paragraphs) {
            String trimmed = paragraph.trim();
            if (EmptyValues.isEmpty(trimmed)) {
                continue;
            }
            if (current.length() > 0 && current.length() + trimmed.length() + 2 > MAX_SECTION_CHARS) {
                pieces.add(current.toString());
                current.setLength(0);
            }
            if (current.length() > 0) {
                current.append("\n\n");
            }
            current.append(trimmed);
        }
        if (current.length() > 0) {
            pieces.add(current.toString());
        }
        return pieces;
    }

    private static String extractFirstHeading(String markdown) {
        int newline = markdown.indexOf('\n');
        String firstLine = (newline >= 0 ? markdown.substring(0, newline) : markdown).trim();
        return firstLine.startsWith("#") ? firstLine : "";
    }

    private static LexicalSection buildLexicalSection(String source, String docTitle, String text) {
        String headingLine = extractSectionHeading(text);
        Set<String> headingTerms = extractWeightedTerms(docTitle + " " + headingLine + " " + source)
                .keySet();
        Map<String, Integer> bodyFreq = countTerms(text);
        return new LexicalSection(source, text, headingTerms, bodyFreq);
    }

    private static String extractSectionHeading(String sectionText) {
        for (String line : sectionText.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("##")) {
                return trimmed;
            }
        }
        return extractFirstHeading(sectionText);
    }

    private static double scoreLexical(
            LexicalSection section, Map<String, Double> queryTerms, double totalQueryWeight) {
        double matchedWeight = 0.0;
        int matchedCount = 0;
        for (Map.Entry<String, Double> entry : queryTerms.entrySet()) {
            String term = entry.getKey();
            double weight = entry.getValue();
            int freq = section.bodyTermFrequency().getOrDefault(term, 0);
            boolean inHeading = section.headingTerms().contains(term);
            if (freq <= 0 && !inHeading) {
                continue;
            }
            matchedCount += 1;
            double tfFactor = 1.0 + Math.min(Math.log1p(freq), 1.5) * 0.25;
            double headingBoost = inHeading ? 1.45 : 1.0;
            matchedWeight += weight * tfFactor * headingBoost;
        }
        if (matchedCount == 0) {
            return 0.0;
        }
        double coverage = matchedWeight / totalQueryWeight;
        // 对命中多个独立词项的片段做轻微奖励,抑制单字偶发碰撞
        double diversityBonus = Math.min(matchedCount, 6) * 0.025;
        return Math.min(1.0, coverage + diversityBonus);
    }

    private static Map<String, Double> extractWeightedTerms(String raw) {
        Map<String, Double> weights = new HashMap<>();
        if (EmptyValues.isBlank(raw)) {
            return weights;
        }
        String lower = raw.toLowerCase(Locale.ROOT);
        Matcher ascii = ASCII_TERM_PATTERN.matcher(lower);
        while (ascii.find()) {
            String token = ascii.group();
            if (token.length() >= 2) {
                // 英文标识符 / 状态码 / 字段名区分度更高,赋予较高权重
                weights.merge(token, token.length() >= 4 ? 2.2 : 1.5, Math::max);
            }
        }
        Matcher cjk = CJK_RUN_PATTERN.matcher(lower);
        while (cjk.find()) {
            String run = cjk.group();
            for (int i = 0; i < run.length() - 1; i++) {
                String bigram = run.substring(i, i + 2);
                weights.merge(bigram, 1.0, Math::max);
            }
        }
        return weights;
    }

    private static Map<String, Integer> countTerms(String raw) {
        Map<String, Integer> counts = new HashMap<>();
        if (EmptyValues.isBlank(raw)) {
            return counts;
        }
        String lower = raw.toLowerCase(Locale.ROOT);
        Matcher ascii = ASCII_TERM_PATTERN.matcher(lower);
        while (ascii.find()) {
            String token = ascii.group();
            if (token.length() >= 2) {
                counts.merge(token, 1, Integer::sum);
            }
        }
        Matcher cjk = CJK_RUN_PATTERN.matcher(lower);
        while (cjk.find()) {
            String run = cjk.group();
            for (int i = 0; i < run.length() - 1; i++) {
                counts.merge(run.substring(i, i + 2), 1, Integer::sum);
            }
        }
        return counts;
    }

    private List<Document> loadAndSplit() {
        TokenTextSplitter splitter = TokenTextSplitter.builder().build();
        List<Document> documents = new ArrayList<>();
        for (String location : properties.getRag().getLocations()) {
            for (Resource resource : resolve(location)) {
                String text = read(resource);
                if (EmptyValues.isBlank(text)) {
                    continue;
                }
                String source = resource.getFilename() == null ? location : resource.getFilename();
                Map<String, Object> metadata = Map.of("source", source);
                Document sourceDocument = new Document(text, metadata);
                List<Document> sourceDocuments = List.of(sourceDocument);
                List<Document> splitDocuments = splitter.apply(sourceDocuments);
                documents.addAll(splitDocuments);
            }
        }
        return documents;
    }

    private List<Resource> resolve(String location) {
        try {
            return List.of(resourceResolver.getResources(location));
        } catch (IOException ex) {
            SwallowedExceptionLogger.info(ConsoleAiKnowledgeBase.class, "catch:resolve-location-failed", ex);
            return List.of();
        }
    }

    private String read(Resource resource) {
        try {
            InputStream input = resource.getInputStream();
            byte[] resourceBytes = input.readAllBytes();
            return new String(resourceBytes, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            SwallowedExceptionLogger.info(ConsoleAiKnowledgeBase.class, "catch:read-resource-failed", ex);
            return null;
        }
    }

    /**
     * 只读读取单篇内置知识库 Markdown 原文，供前端点击「参考来源」胶囊时安全渲染查阅。
     * 仅允许命中 {@code properties.getRag().getLocations()} 实际解析出的白名单文件名，杜绝路径穿越。
     */
    public static Optional<KnowledgeDocument> loadDocument(ConsoleAiProperties properties, String sourceName) {
        if (properties == null || EmptyValues.isBlank(sourceName)) {
            return Optional.empty();
        }
        String normalized = sourceName.trim();
        if (normalized.contains("..")
                || !SAFE_SOURCE_NAME_PATTERN.matcher(normalized).matches()) {
            return Optional.empty();
        }
        ResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
        for (String location : properties.getRag().getLocations()) {
            Resource[] resources;
            try {
                resources = resolver.getResources(location);
            } catch (IOException ex) {
                SwallowedExceptionLogger.info(ConsoleAiKnowledgeBase.class, "catch:resolve-doc-location-failed", ex);
                continue;
            }
            for (Resource resource : resources) {
                if (!normalized.equals(resource.getFilename())) {
                    continue;
                }
                try (InputStream input = resource.getInputStream()) {
                    String content = new String(input.readAllBytes(), StandardCharsets.UTF_8).trim();
                    if (EmptyValues.isBlank(content)) {
                        return Optional.empty();
                    }
                    String firstHeading = extractFirstHeading(content)
                            .replaceFirst("^#+\\s*", "")
                            .trim();
                    String title = EmptyValues.hasText(firstHeading) ? firstHeading : normalized;
                    return Optional.of(new KnowledgeDocument(normalized, title, content));
                } catch (IOException ex) {
                    SwallowedExceptionLogger.info(ConsoleAiKnowledgeBase.class, "catch:read-doc-failed", ex);
                    return Optional.empty();
                }
            }
        }
        return Optional.empty();
    }

    /** 检索命中的片段:来源文件名 + 文本 + 相关性分。 */
    public record Snippet(String source, String text, double score) {}

    /** 单篇知识库文档只读视图（用于前端安全渲染查阅）。 */
    public record KnowledgeDocument(String source, String title, String content) {}

    @SuppressWarnings("java:S6218")
    private record Chunk(String source, String text, float[] vector) {}

    private record LexicalSection(
            String source, String text, Set<String> headingTerms, Map<String, Integer> bodyTermFrequency) {}
}
