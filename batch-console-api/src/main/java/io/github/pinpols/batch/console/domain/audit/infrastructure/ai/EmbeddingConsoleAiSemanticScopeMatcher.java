package io.github.pinpols.batch.console.domain.audit.infrastructure.ai;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.enums.AiPromptCategory;
import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.config.ConsoleAiProperties;
import io.github.pinpols.batch.console.domain.audit.service.ConsoleAiSemanticScopeMatcher;
import io.github.pinpols.batch.console.domain.audit.service.ConsoleAiSensitiveDataRedactor;
import io.github.pinpols.batch.console.domain.audit.service.guard.ConsoleAiGuardRuleSet;

/**
 * 轻量语义路由适配器：复用现有 {@link EmbeddingModel} 与领域锚点句的余弦相似度，
 * 在词法规则与绑定对象均未命中时识别自然口语化的批量运维提问。
 *
 * <p>安全与降级约定：
 * <ul>
 *   <li>外发嵌入前强制经 {@link ConsoleAiSensitiveDataRedactor#redact} 脱敏（遵循 AI-SEC-04）；</li>
 *   <li>未配置 {@link EmbeddingModel}、开关关闭或嵌入调用异常时静默返回 empty，不阻断主链路。</li>
 * </ul>
 */
@Slf4j
@Component
public class EmbeddingConsoleAiSemanticScopeMatcher implements ConsoleAiSemanticScopeMatcher {

    private final ConsoleAiProperties properties;
    private final ObjectProvider<EmbeddingModel> embeddingModelProvider;
    private final ConsoleAiGuardRuleSet ruleSet;

    private volatile List<AnchorVector> cachedAnchors;

    @Autowired
    public EmbeddingConsoleAiSemanticScopeMatcher(
            ConsoleAiProperties properties, ObjectProvider<EmbeddingModel> embeddingModelProvider) {
        this(properties, embeddingModelProvider, ConsoleAiGuardRuleSet.defaultRuleSet());
    }

    EmbeddingConsoleAiSemanticScopeMatcher(
            ConsoleAiProperties properties,
            ObjectProvider<EmbeddingModel> embeddingModelProvider,
            ConsoleAiGuardRuleSet ruleSet) {
        this.properties = properties;
        this.embeddingModelProvider = embeddingModelProvider;
        this.ruleSet = ruleSet;
    }

    @Override
    public Optional<AiPromptCategory> match(String scopeText) {
        ConsoleAiProperties.SemanticRouter config = properties.getSemanticRouter();
        if (config == null || !config.isEnabled() || !EmptyValues.hasText(scopeText)) {
            return Optional.empty();
        }
        EmbeddingModel model = embeddingModelProvider == null ? null : embeddingModelProvider.getIfAvailable();
        if (model == null) {
            return Optional.empty();
        }
        String sanitized = ConsoleAiSensitiveDataRedactor.redact(scopeText.trim());
        if (sanitized.length() > config.getMaxQueryChars()) {
            sanitized = sanitized.substring(0, config.getMaxQueryChars());
        }
        try {
            List<AnchorVector> anchors = ensureAnchorVectors(model);
            if (EmptyValues.isEmpty(anchors)) {
                return Optional.empty();
            }
            float[] queryVector = model.embed(sanitized);
            if (queryVector == null || queryVector.length == 0) { // empty-check: allow - float[] 原始类型数组长度校验
                return Optional.empty();
            }
            AiPromptCategory bestCategory = null;
            double bestScore = config.getMinScore();
            for (AnchorVector anchor : anchors) {
                double score = VectorSimilarity.cosine(queryVector, anchor.vector());
                if (score >= bestScore) {
                    bestScore = score;
                    bestCategory = anchor.category();
                }
            }
            return Optional.ofNullable(bestCategory);
        } catch (RuntimeException ex) {
            SwallowedExceptionLogger.warn(
                    EmbeddingConsoleAiSemanticScopeMatcher.class, "ai-semantic-router-fallback", ex);
            return Optional.empty();
        }
    }

    private List<AnchorVector> ensureAnchorVectors(EmbeddingModel model) {
        List<AnchorVector> existing = cachedAnchors;
        if (existing != null) {
            return existing;
        }
        synchronized (this) {
            if (cachedAnchors != null) {
                return cachedAnchors;
            }
            List<AnchorVector> built = buildAnchorVectors(model);
            cachedAnchors = built;
            return built;
        }
    }

    private List<AnchorVector> buildAnchorVectors(EmbeddingModel model) {
        Map<AiPromptCategory, List<String>> anchorsByCategory = ruleSet.semanticAnchors();
        if (EmptyValues.isEmpty(anchorsByCategory)) {
            return List.of();
        }
        List<AiPromptCategory> categories = new ArrayList<>();
        List<String> texts = new ArrayList<>();
        for (Map.Entry<AiPromptCategory, List<String>> entry : anchorsByCategory.entrySet()) {
            for (String sentence : entry.getValue()) {
                if (EmptyValues.hasText(sentence)) {
                    categories.add(entry.getKey());
                    texts.add(sentence);
                }
            }
        }
        if (EmptyValues.isEmpty(texts)) {
            return List.of();
        }
        List<float[]> embeddings = model.embed(texts);
        int size = Math.min(categories.size(), embeddings.size());
        List<AnchorVector> result = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            float[] vec = embeddings.get(i);
            if (vec != null && vec.length > 0) { // empty-check: allow - float[] 原始类型数组长度校验
                result.add(new AnchorVector(categories.get(i), vec));
            }
        }
        return List.copyOf(result);
    }

    private record AnchorVector(AiPromptCategory category, float[] vector) {}
}
