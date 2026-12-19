package io.github.pinpols.batch.console.domain.rbac.support;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;

import io.github.pinpols.batch.common.utils.EmptyValues;

/**
 * 反向代理 {@code /docs/*} 静态文档站的两级路径访问策略（配合 Nginx {@code auth_request} + {@code X-Original-URI}）。
 *
 * <ul>
 *   <li>非文档站路径或未传 {@code X-Original-URI}：保持原登录态探活语义（已认证即放行）。
 *   <li>产品使用指南与站点运行静态资源（首页、用户指南子树、静态资源目录及根级静态清单）：所有已认证角色放行。
 *   <li>后端架构/运维/压测、前端工程/运维与架构图等其余站点路径：仅平台级角色（{@code ROLE_ADMIN}、
 *       {@code ROLE_AUDITOR}）放行，租户角色返回 403；任何路径穿越或非法编码均 fail-closed 拒绝。
 * </ul>
 */
public final class DocsAccessPolicy {

    private static final String DOCS_ROOT = "/docs";
    private static final String DOCS_PREFIX = "/docs/";
    private static final String INTERNAL_SUBPATH = "/internal";
    private static final String INTERNAL_SUBPATH_PREFIX = "/internal/";
    private static final String USER_GUIDE_SUBPATH = "/frontend/user-guide";
    private static final String USER_GUIDE_SUBPATH_PREFIX = "/frontend/user-guide/";
    private static final String ASSETS_SUBPATH_PREFIX = "/assets/";
    private static final Set<String> PUBLIC_SUBPATHS =
            Set.of("", "/", "/index.html", "/hashmap.json", "/vp-icons.css", "/favicon.ico");
    private static final Set<String> PLATFORM_DOC_ROLES = Set.of(ConsoleRoles.ADMIN, ConsoleRoles.AUDITOR);

    private DocsAccessPolicy() {}

    /** 判断当前已认证主体是否允许访问 {@code originalUri}。 */
    public static boolean isAllowed(String originalUri, Authentication authentication) {
        if (EmptyValues.isBlank(originalUri)) {
            return true;
        }
        String rawPath = stripQueryAndFragment(originalUri.trim());
        if (!isDocsPath(rawPath)) {
            return true;
        }
        if (hasPlatformDocRole(authentication)) {
            return true;
        }
        String decoded = decodeSafely(rawPath);
        if (decoded == null || containsTraversalOrInvalidChars(rawPath) || containsTraversalOrInvalidChars(decoded)) {
            return false;
        }
        String normalized = collapseSlashes(decoded);
        return isPublicDocsPath(normalized);
    }

    private static boolean isDocsPath(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        return DOCS_ROOT.equals(lower) || lower.startsWith(DOCS_PREFIX);
    }

    private static boolean isPublicDocsPath(String normalizedPath) {
        if (!normalizedPath.toLowerCase(Locale.ROOT).startsWith(DOCS_ROOT)) {
            return false;
        }
        String subPath = normalizedPath.substring(DOCS_ROOT.length());
        String lowerSubPath = subPath.toLowerCase(Locale.ROOT);
        if (INTERNAL_SUBPATH.equals(lowerSubPath) || lowerSubPath.startsWith(INTERNAL_SUBPATH_PREFIX)) {
            return false;
        }
        if (PUBLIC_SUBPATHS.contains(subPath)) {
            return true;
        }
        return USER_GUIDE_SUBPATH.equals(subPath)
                || subPath.startsWith(USER_GUIDE_SUBPATH_PREFIX)
                || subPath.startsWith(ASSETS_SUBPATH_PREFIX);
    }

    private static boolean hasPlatformDocRole(Authentication authentication) {
        if (authentication == null || authentication.getAuthorities() == null) {
            return false;
        }
        for (GrantedAuthority authority : authentication.getAuthorities()) {
            if (authority != null && PLATFORM_DOC_ROLES.contains(authority.getAuthority())) {
                return true;
            }
        }
        return false;
    }

    private static String stripQueryAndFragment(String uri) {
        int queryIdx = uri.indexOf('?');
        int hashIdx = uri.indexOf('#');
        int cut = -1;
        if (queryIdx >= 0 && hashIdx >= 0) {
            cut = Math.min(queryIdx, hashIdx);
        } else if (queryIdx >= 0) {
            cut = queryIdx;
        } else if (hashIdx >= 0) {
            cut = hashIdx;
        }
        return cut >= 0 ? uri.substring(0, cut) : uri;
    }

    private static String decodeSafely(String rawPath) {
        try {
            String first = URLDecoder.decode(rawPath, StandardCharsets.UTF_8);
            // 防二次编码绕过（如 %252e%252e），若解码后仍含 % 则再解一次做检查。
            return first.indexOf('%') >= 0 ? URLDecoder.decode(first, StandardCharsets.UTF_8) : first;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static boolean containsTraversalOrInvalidChars(String path) {
        if (path.indexOf('\\') >= 0 || path.indexOf('\0') >= 0) {
            return true;
        }
        String[] segments = path.split("/");
        for (String segment : segments) {
            if ("..".equals(segment) || ".".equals(segment)) {
                return true;
            }
        }
        return false;
    }

    private static String collapseSlashes(String path) {
        StringBuilder builder = new StringBuilder(path.length());
        boolean previousSlash = false;
        for (int i = 0; i < path.length(); i++) {
            char ch = path.charAt(i);
            if (ch == '/') {
                if (!previousSlash) {
                    builder.append(ch);
                }
                previousSlash = true;
            } else {
                builder.append(ch);
                previousSlash = false;
            }
        }
        return builder.toString();
    }
}
