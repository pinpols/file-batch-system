package io.github.pinpols.batch.testing;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.lang.reflect.RecordComponent;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.RegexPatternTypeFilter;
import org.springframework.stereotype.Controller;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Constraint;
import jakarta.validation.Valid;

/**
 * Bean Validation 死约束契约守卫：
 *
 * <ul>
 *   <li>控制器 {@code @RequestBody} / {@code @ModelAttribute} 入参类型声明了 Jakarta Validation 约束时，参数必须标注
 *       {@link Valid} 或 {@link Validated}；
 *   <li>{@link ConfigurationProperties} 配置类声明了校验约束或 {@link Valid} 时，类上必须标注 {@link Validated}。
 * </ul>
 */
public final class BeanValidationContractVerifier {

    private BeanValidationContractVerifier() {}

    public static void assertNoDeadConstraints(String basePackage, ClassLoader classLoader) throws Exception {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new RegexPatternTypeFilter(Pattern.compile(".*")));

        Map<String, String> deadControllerParams = new TreeMap<>();
        Map<String, String> deadConfigProperties = new TreeMap<>();

        for (BeanDefinition candidate : scanner.findCandidateComponents(basePackage)) {
            String className = candidate.getBeanClassName();
            if (className == null || isTestClassName(className)) {
                continue;
            }
            Class<?> type = loadClassIfAvailable(className, classLoader);
            if (type == null) {
                continue;
            }
            if (isController(type)) {
                collectDeadControllerParams(type, deadControllerParams);
            }
            if (AnnotatedElementUtils.hasAnnotation(type, ConfigurationProperties.class)) {
                collectDeadConfigProperties(type, deadConfigProperties);
            }
        }

        assertThat(deadControllerParams)
                .as("发现带校验注解的 @RequestBody/@ModelAttribute DTO 未在控制器入参标注 @Valid/@Validated（死约束）")
                .hasSize(0);
        assertThat(deadConfigProperties)
                .as("发现带校验注解的 @ConfigurationProperties 未在类上标注 @Validated（死约束）")
                .hasSize(0);
    }

    private static boolean isTestClassName(String className) {
        return className.endsWith("Test") || className.endsWith("IT") || className.contains("Test$");
    }

    private static Class<?> loadClassIfAvailable(String className, ClassLoader classLoader) {
        try {
            return Class.forName(className, false, classLoader);
        } catch (ClassNotFoundException | NoClassDefFoundError ignored) {
            return null;
        }
    }

    private static boolean isController(Class<?> type) {
        return AnnotatedElementUtils.hasAnnotation(type, RestController.class)
                || AnnotatedElementUtils.hasAnnotation(type, Controller.class);
    }

    private static void collectDeadControllerParams(Class<?> controllerType, Map<String, String> violations) {
        for (Method method : controllerType.getDeclaredMethods()) {
            for (Parameter parameter : method.getParameters()) {
                boolean isBoundPayload = AnnotatedElementUtils.hasAnnotation(parameter, RequestBody.class)
                        || AnnotatedElementUtils.hasAnnotation(parameter, ModelAttribute.class);
                if (!isBoundPayload) {
                    continue;
                }
                boolean hasValidationTrigger = AnnotatedElementUtils.hasAnnotation(parameter, Valid.class)
                        || AnnotatedElementUtils.hasAnnotation(parameter, Validated.class);
                if (hasValidationTrigger) {
                    continue;
                }
                if (declaresValidationConstraint(parameter.getType(), new HashSet<>())) {
                    String key =
                            controllerType.getSimpleName() + "#" + method.getName() + "(" + parameter.getName() + ")";
                    violations.put(key, parameter.getType().getName());
                }
            }
        }
    }

    private static void collectDeadConfigProperties(Class<?> propertiesType, Map<String, String> violations) {
        if (AnnotatedElementUtils.hasAnnotation(propertiesType, Validated.class)) {
            return;
        }
        if (declaresValidationConstraint(propertiesType, new HashSet<>())) {
            violations.put(propertiesType.getSimpleName(), propertiesType.getName());
        }
    }

    private static boolean declaresValidationConstraint(Class<?> type, Set<Class<?>> visited) {
        if (type == null
                || type.isPrimitive()
                || type.isEnum()
                || type.isArray()
                || type.getName().startsWith("java.")
                || type.getName().startsWith("javax.")
                || type.getName().startsWith("jakarta.")
                || !visited.add(type)) {
            return false;
        }
        if (hasConstraintAnnotation(type)) {
            return true;
        }
        if (type.isRecord()) {
            for (RecordComponent component : type.getRecordComponents()) {
                if (hasConstraintOrValid(component)) {
                    return true;
                }
            }
        }
        for (Field field : type.getDeclaredFields()) {
            if (hasConstraintOrValid(field)) {
                return true;
            }
        }
        for (Method method : type.getDeclaredMethods()) {
            if (method.getParameterCount() == 0 && hasConstraintOrValid(method)) {
                return true;
            }
        }
        return declaresValidationConstraint(type.getSuperclass(), visited);
    }

    private static boolean hasConstraintOrValid(AnnotatedElement element) {
        return AnnotatedElementUtils.hasAnnotation(element, Valid.class) || hasConstraintAnnotation(element);
    }

    private static boolean hasConstraintAnnotation(AnnotatedElement element) {
        for (Annotation annotation : element.getAnnotations()) {
            Class<? extends Annotation> annotationType = annotation.annotationType();
            if (annotationType.isAnnotationPresent(Constraint.class)) {
                return true;
            }
            if (annotationType.getName().startsWith("jakarta.validation.constraints.")) {
                return true;
            }
        }
        return false;
    }
}
