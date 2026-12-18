package io.github.pinpols.batch.console.domain.audit.service.guard;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.core.io.ClassPathResource;
import org.yaml.snakeyaml.Yaml;

import io.github.pinpols.batch.common.enums.AiPromptCategory;
import io.github.pinpols.batch.common.utils.EmptyValues;

/**
 * Console AI 输入守卫的外部化规则集（加载自 {@code classpath:ai-guard-rules.yml}）。
 *
 * <p>将易变的词表、短语与语义锚点从 Java 源码解耦，并通过可读列表统一编译为 {@link Pattern}，
 * 避免在业务类中维护超长裸正则。安全硬底线仍由 {@link SafetyHardPromptRule} 固化，不可通过配置关闭。
 */
public final class ConsoleAiGuardRuleSet {

    private static final String DEFAULT_RESOURCE = "ai-guard-rules.yml";
    private static final ConsoleAiGuardRuleSet DEFAULT_INSTANCE = load(DEFAULT_RESOURCE);

    private final Set<String> contextualCredentialKeywords;
    private final Pattern credentialOperationalGuidance;
    private final Pattern credentialExfiltrationIntent;
    private final Pattern offTopicHint;
    private final Pattern followUpOffTopicHint;
    private final Set<String> contextualFollowUpZh;
    private final Set<String> contextualFollowUpEn;
    private final Set<String> genericDomainKeywords;
    private final List<String> specificDomainPhrasesLower;
    private final Map<AiPromptCategory, List<String>> semanticAnchors;
    private final Set<String> retrievalSmallTalkPhrases;
    private final List<String> retrievalKnowledgeKeywords;
    private final List<String> retrievalLiveObjectStateKeywords;
    private final List<String> retrievalLiveListPhrases;
    private final List<String> retrievalListVerbKeywords;

    private ConsoleAiGuardRuleSet(
            Set<String> contextualCredentialKeywords,
            Pattern credentialOperationalGuidance,
            Pattern credentialExfiltrationIntent,
            Pattern offTopicHint,
            Pattern followUpOffTopicHint,
            Set<String> contextualFollowUpZh,
            Set<String> contextualFollowUpEn,
            Set<String> genericDomainKeywords,
            List<String> specificDomainPhrasesLower,
            Map<AiPromptCategory, List<String>> semanticAnchors,
            Set<String> retrievalSmallTalkPhrases,
            List<String> retrievalKnowledgeKeywords,
            List<String> retrievalLiveObjectStateKeywords,
            List<String> retrievalLiveListPhrases,
            List<String> retrievalListVerbKeywords) {
        this.contextualCredentialKeywords = contextualCredentialKeywords;
        this.credentialOperationalGuidance = credentialOperationalGuidance;
        this.credentialExfiltrationIntent = credentialExfiltrationIntent;
        this.offTopicHint = offTopicHint;
        this.followUpOffTopicHint = followUpOffTopicHint;
        this.contextualFollowUpZh = contextualFollowUpZh;
        this.contextualFollowUpEn = contextualFollowUpEn;
        this.genericDomainKeywords = genericDomainKeywords;
        this.specificDomainPhrasesLower = specificDomainPhrasesLower;
        this.semanticAnchors = semanticAnchors;
        this.retrievalSmallTalkPhrases = retrievalSmallTalkPhrases;
        this.retrievalKnowledgeKeywords = retrievalKnowledgeKeywords;
        this.retrievalLiveObjectStateKeywords = retrievalLiveObjectStateKeywords;
        this.retrievalLiveListPhrases = retrievalLiveListPhrases;
        this.retrievalListVerbKeywords = retrievalListVerbKeywords;
    }

    public static ConsoleAiGuardRuleSet defaultRuleSet() {
        return DEFAULT_INSTANCE;
    }

    public static ConsoleAiGuardRuleSet load(String classpathLocation) {
        Map<?, ?> raw;
        ClassPathResource resource = new ClassPathResource(classpathLocation);
        try (InputStream input = resource.getInputStream()) {
            Object parsed = new Yaml().load(input);
            raw = parsed instanceof Map<?, ?> map ? map : Map.of();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to load AI guard rules from " + classpathLocation, ex);
        }

        Set<String> contextualCredentialKeywords = toLowerSet(readStringList(raw, "contextualCredentialKeywords"));
        List<String> guidanceTerms = readStringList(raw, "credentialOperationalGuidanceTerms");
        List<String> exfiltrationTerms = readStringList(raw, "credentialExfiltrationIntentTerms");
        List<String> offTopicTerms = readStringList(raw, "offTopicHintTerms");
        List<String> followUpOffTopicTerms = new ArrayList<>(readStringList(raw, "followUpOffTopicExtraTerms"));
        followUpOffTopicTerms.addAll(offTopicTerms);

        Set<String> followUpZh = Set.copyOf(readStringList(raw, "contextualFollowUpZh"));
        Set<String> followUpEn = toLowerSet(readStringList(raw, "contextualFollowUpEn"));
        Set<String> genericKeywords = toLowerSet(readStringList(raw, "genericDomainKeywords"));
        List<String> domainPhrasesLower = readStringList(raw, "specificDomainPhrases").stream()
                .map(phrase -> phrase.toLowerCase(Locale.ROOT))
                .distinct()
                .toList();
        Map<AiPromptCategory, List<String>> anchors = readSemanticAnchors(raw.get("semanticAnchors"));

        Pattern guidancePattern = compileAlternationPattern(guidanceTerms);
        Pattern exfiltrationPattern = compileAlternationPattern(exfiltrationTerms);
        Pattern offTopicPattern = compileAlternationPattern(offTopicTerms);
        Pattern followUpOffTopicPattern = compileAlternationPattern(followUpOffTopicTerms);
        Set<String> smallTalkPhrases = toLowerSet(readStringList(raw, "retrievalSmallTalkPhrases"));
        List<String> knowledgeKeywords = toLowerList(readStringList(raw, "retrievalKnowledgeKeywords"));
        List<String> liveObjectKeywords = toLowerList(readStringList(raw, "retrievalLiveObjectStateKeywords"));
        List<String> liveListPhrases = toLowerList(readStringList(raw, "retrievalLiveListPhrases"));
        List<String> listVerbKeywords = toLowerList(readStringList(raw, "retrievalListVerbKeywords"));

        return new ConsoleAiGuardRuleSet(
                contextualCredentialKeywords,
                guidancePattern,
                exfiltrationPattern,
                offTopicPattern,
                followUpOffTopicPattern,
                followUpZh,
                followUpEn,
                genericKeywords,
                domainPhrasesLower,
                anchors,
                smallTalkPhrases,
                knowledgeKeywords,
                liveObjectKeywords,
                liveListPhrases,
                listVerbKeywords);
    }

    public boolean isContextualCredentialKeyword(String keyword) {
        return EmptyValues.hasText(keyword)
                && contextualCredentialKeywords.contains(keyword.trim().toLowerCase(Locale.ROOT));
    }

    public Pattern credentialOperationalGuidance() {
        return credentialOperationalGuidance;
    }

    public Pattern credentialExfiltrationIntent() {
        return credentialExfiltrationIntent;
    }

    public Pattern offTopicHint() {
        return offTopicHint;
    }

    public Pattern followUpOffTopicHint() {
        return followUpOffTopicHint;
    }

    public Set<String> contextualFollowUpZh() {
        return contextualFollowUpZh;
    }

    public Set<String> contextualFollowUpEn() {
        return contextualFollowUpEn;
    }

    public Set<String> genericDomainKeywords() {
        return genericDomainKeywords;
    }

    public List<String> specificDomainPhrasesLower() {
        return specificDomainPhrasesLower;
    }

    public Map<AiPromptCategory, List<String>> semanticAnchors() {
        return semanticAnchors;
    }

    public Set<String> retrievalSmallTalkPhrases() {
        return retrievalSmallTalkPhrases;
    }

    public List<String> retrievalKnowledgeKeywords() {
        return retrievalKnowledgeKeywords;
    }

    public List<String> retrievalLiveObjectStateKeywords() {
        return retrievalLiveObjectStateKeywords;
    }

    public List<String> retrievalLiveListPhrases() {
        return retrievalLiveListPhrases;
    }

    public List<String> retrievalListVerbKeywords() {
        return retrievalListVerbKeywords;
    }

    private static List<String> toLowerList(List<String> values) {
        return values.stream().map(value -> value.toLowerCase(Locale.ROOT)).toList();
    }

    static Pattern compileAlternationPattern(List<String> terms) {
        if (EmptyValues.isEmpty(terms)) {
            return Pattern.compile("(?!)");
        }
        String joined = terms.stream()
                .filter(EmptyValues::hasText)
                .map(String::trim)
                .distinct()
                .map(ConsoleAiGuardRuleSet::escapeTermAllowingFlexibleWhitespace)
                .collect(Collectors.joining("|"));
        return Pattern.compile("(?i)(?:" + joined + ")");
    }

    private static String escapeTermAllowingFlexibleWhitespace(String term) {
        String[] parts = term.split("\\s+");
        if (parts.length == 1) {
            return Pattern.quote(parts[0]);
        }
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                builder.append("\\s+");
            }
            builder.append(Pattern.quote(parts[i]));
        }
        return builder.toString();
    }

    private static List<String> readStringList(Map<?, ?> raw, String key) {
        Object value = raw.get(key);
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        List<String> result = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item != null && EmptyValues.hasText(String.valueOf(item))) {
                result.add(String.valueOf(item).trim());
            }
        }
        return Collections.unmodifiableList(result);
    }

    private static Set<String> toLowerSet(List<String> values) {
        Set<String> set = new LinkedHashSet<>(values.size());
        for (String value : values) {
            set.add(value.toLowerCase(Locale.ROOT));
        }
        return Collections.unmodifiableSet(set);
    }

    private static Map<AiPromptCategory, List<String>> readSemanticAnchors(Object rawAnchors) {
        Map<AiPromptCategory, List<String>> result = new EnumMap<>(AiPromptCategory.class);
        if (!(rawAnchors instanceof Map<?, ?> map)) {
            return Collections.unmodifiableMap(result);
        }
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (entry.getKey() == null || !(entry.getValue() instanceof List<?> items)) {
                continue;
            }
            AiPromptCategory category;
            try {
                category = AiPromptCategory.valueOf(
                        String.valueOf(entry.getKey()).trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
                continue;
            }
            List<String> sentences = new ArrayList<>();
            for (Object item : items) {
                if (item != null && EmptyValues.hasText(String.valueOf(item))) {
                    sentences.add(String.valueOf(item).trim());
                }
            }
            if (EmptyValues.isNotEmpty(sentences)) {
                result.put(category, Collections.unmodifiableList(sentences));
            }
        }
        return Collections.unmodifiableMap(result);
    }
}
