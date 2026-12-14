package io.github.pinpols.batch.common.startup;

import java.io.IOException;
import java.net.URI;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.jar.JarFile;
import java.util.jar.Manifest;

import io.github.pinpols.batch.common.utils.EmptyValues;

/**
 * 运行包的构建身份：应用名、Maven 版本和 MANIFEST 中的源码版本。
 *
 * <p>源码版本由 {@code build-apps.sh} 或镜像构建参数写入 {@code Implementation-Build-SHA}；直接执行 {@code mvnw
 * package} 时为 {@code unknown}，调用方必须保留这一事实，不能把未注入来源的包当作已验证版本。
 */
public record BuildIdentity(String app, String version, String commit) {

    static final String VERSION_ATTRIBUTE = "Implementation-Version";
    static final String COMMIT_ATTRIBUTE = "Implementation-Build-SHA";
    static final String UNKNOWN = "unknown";

    /** 读取当前运行包的身份；无法读取 MANIFEST 时版本与来源保持 unknown。 */
    public static BuildIdentity current(String app) {
        Manifest manifest = readOwnManifest();
        String version = attribute(manifest, VERSION_ATTRIBUTE);
        if (version == null) {
            Package module = BuildIdentity.class.getPackage();
            version = module == null ? null : module.getImplementationVersion();
        }
        return fromManifestValues(app, version, attribute(manifest, COMMIT_ATTRIBUTE));
    }

    static BuildIdentity fromManifest(Manifest manifest, String app) {
        return fromManifestValues(app, attribute(manifest, VERSION_ATTRIBUTE), attribute(manifest, COMMIT_ATTRIBUTE));
    }

    private static BuildIdentity fromManifestValues(String app, String version, String commit) {
        return new BuildIdentity(textOrUnknown(app), textOrUnknown(version), textOrUnknown(commit));
    }

    /** 稳定的一行描述，供启动日志与排查复制。 */
    public String describe() {
        return "app=" + app + " version=" + version + " commit=" + commit;
    }

    static Manifest readOwnManifest() {
        CodeSource source = BuildIdentity.class.getProtectionDomain().getCodeSource();
        if (source == null || source.getLocation() == null) {
            return null;
        }
        Path path = jarPathOf(source.getLocation());
        if (path == null || !Files.isRegularFile(path)) {
            return null;
        }
        try (JarFile jar = new JarFile(path.toFile())) {
            return jar.getManifest();
        } catch (IOException ex) {
            return null;
        }
    }

    /**
     * 定位承载当前类的 JAR 文件。
     *
     * <p>Spring Boot 可执行包以 {@code jar:file:/app.jar!/BOOT-INF/classes!/} 形式暴露类路径，直接按文件系统路径打开会
     * 失败；这里取第一个 {@code !/} 之前的外层 JAR。IDE 的 {@code target/classes} 目录返回该目录，由调用方判为非文件。
     */
    static Path jarPathOf(URL location) {
        return jarPathOf(location.toExternalForm());
    }

    static Path jarPathOf(String text) {
        // Boot Loader 的 nested 地址将外层包与内部依赖用 /! 分隔。
        if (text.startsWith("jar:nested:/")) {
            int end = text.indexOf("/!");
            if (end < 0) {
                return null;
            }
            text = "file:" + text.substring("jar:nested:".length(), end);
        }
        if (text.startsWith("jar:")) {
            int separator = text.indexOf("!/");
            if (separator <= 4) {
                return null;
            }
            text = text.substring(4, separator);
        }
        try {
            URI uri = URI.create(text);
            if (!"file".equals(uri.getScheme())) {
                return null;
            }
            return Path.of(uri);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static String attribute(Manifest manifest, String name) {
        if (manifest == null) {
            return null;
        }
        String value = manifest.getMainAttributes().getValue(name);
        return EmptyValues.isBlank(value) ? null : value;
    }

    private static String textOrUnknown(String value) {
        return EmptyValues.isBlank(value) ? UNKNOWN : value;
    }
}
