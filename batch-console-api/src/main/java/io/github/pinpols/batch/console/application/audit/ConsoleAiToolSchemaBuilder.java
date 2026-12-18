package io.github.pinpols.batch.console.application.audit;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/** 按 {@link Tool} 与 {@link ToolParam} 注解自动生成工具 Schema 近似文本（供 Token 预算遥测使用）。 */
final class ConsoleAiToolSchemaBuilder {

    private ConsoleAiToolSchemaBuilder() {}

    static String build(Class<?> toolHostClass) {
        List<Method> toolMethods = new ArrayList<>();
        for (Method method : toolHostClass.getDeclaredMethods()) {
            if (method.isAnnotationPresent(Tool.class)) {
                toolMethods.add(method);
            }
        }
        toolMethods.sort(Comparator.comparing(Method::getName));
        StringBuilder schema = new StringBuilder();
        for (Method method : toolMethods) {
            Tool tool = method.getAnnotation(Tool.class);
            schema.append("{\"type\":\"function\",\"function\":{\"name\":\"")
                    .append(method.getName())
                    .append("\",\"description\":\"")
                    .append(tool.description())
                    .append("\",\"parameters\":{\"type\":\"object\",\"properties\":{");
            Parameter[] params = method.getParameters();
            for (int i = 0; i < params.length; i++) {
                Parameter param = params[i];
                ToolParam toolParam = param.getAnnotation(ToolParam.class);
                if (i > 0) {
                    schema.append(',');
                }
                schema.append('"')
                        .append(param.getName())
                        .append("\":{\"type\":\"")
                        .append(param.getType().getSimpleName().toLowerCase(Locale.ROOT))
                        .append("\",\"description\":\"")
                        .append(toolParam == null ? "" : toolParam.description())
                        .append("\"}");
            }
            schema.append("}}}}\n");
        }
        return schema.toString();
    }
}
