package io.github.pinpols.batch.console.domain.audit.service.guard;

import java.util.Locale;
import java.util.regex.Pattern;

import io.github.pinpols.batch.common.utils.EmptyValues;

/** 上下文短句续问识别器：仅匹配完整短句追问，拒绝夹带离题内容或文本附件的借道请求。 */
public final class ConsoleAiFollowUpMatcher {

    private static final int MAX_FOLLOW_UP_CHARS = 36;
    private static final int MAX_SHORT_ZH_CHARS = 20;
    private static final Pattern FOLLOW_UP_PUNCTUATION = Pattern.compile("[.?!。？！…]+$");
    private static final Pattern SHORT_FOLLOW_UP_ZH = Pattern.compile(
            "^(?:请)?(?:帮我|给我)?(?:第\\s*[一二三四五六七八九十0-9]+\\s*[步点条项个]|这[个条些里点步]|上[述面一]|刚才|下一步|后续)?"
                    + "(?:再|继续|详细|具体|简单)?(?:展开|说明|解释|分析|说说|讲讲|简述|补充|总结|列出|举个例子|给个例子)?"
                    + "(?:一下|下)?"
                    + "(?:第\\s*[一二三四五六七八九十0-9]+\\s*[步点条项个]|这[个条些里点步]|上[述面一]|刚才|下一步|后续)?"
                    + "(?:要?怎么(?:做|办|操作|处理|解决|排查|修复|配置|改|看|查)|去哪(?:看|查|改)|在哪里(?:看|查|配)|为什么|啥原因|什么原因|还有吗|还有哪些|然后呢|继续|详细点)?$");

    private final ConsoleAiGuardRuleSet rules;

    public ConsoleAiFollowUpMatcher(ConsoleAiGuardRuleSet rules) {
        this.rules = rules;
    }

    public boolean isContextualFollowUp(String prompt) {
        if (!EmptyValues.hasText(prompt) || prompt.contains("[Reference file:")) {
            return false;
        }
        String trimmed = prompt.trim();
        if (trimmed.length() > MAX_FOLLOW_UP_CHARS
                || trimmed.contains("\n")
                || rules.followUpOffTopicHint().matcher(trimmed).find()) {
            return false;
        }
        String text = FOLLOW_UP_PUNCTUATION.matcher(trimmed).replaceFirst("").trim();
        if (EmptyValues.isEmpty(text)) {
            return false;
        }
        String chineseText = text.startsWith("请") ? text.substring(1).trim() : text;
        if (rules.contextualFollowUpZh().contains(chineseText)
                || rules.contextualFollowUpEn().contains(text.toLowerCase(Locale.ROOT))) {
            return true;
        }
        return text.length() <= MAX_SHORT_ZH_CHARS
                && SHORT_FOLLOW_UP_ZH.matcher(text).matches();
    }
}
