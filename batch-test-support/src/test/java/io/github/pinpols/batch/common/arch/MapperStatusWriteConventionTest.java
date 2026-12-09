package io.github.pinpols.batch.common.arch;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;

/** 守护 Mapper XML 的状态写入边界，目标状态由 Java 领域方法提供。 */
@DisplayName("Mapper 状态写入约定：目标状态通过参数传入")
class MapperStatusWriteConventionTest {

    private static final Path REPO_ROOT = Path.of("..").toAbsolutePath().normalize();
    private static final Set<String> STATEMENTS = Set.of("insert", "update", "select");
    private static final Pattern SQL_TOKEN = Pattern.compile(
            "(?s)--[^\\r\\n]*|/\\*.*?\\*/|'(?:''|[^'])*'|\"(?:\"\"|[^\"])*\"|[#$]\\{[^}]*}|[a-zA-Z_][a-zA-Z_0-9]*|[().,=;]");
    private static final Pattern STATUS_LITERAL = Pattern.compile("(?i)'[A-Z][A-Z0-9_]*'");

    @Test
    @DisplayName("全仓 Mapper 的写语句和引用片段不得固定赋值目标状态")
    void shouldParameterizeTargetStatus_whenMapperUpdatesState() throws Exception {
        List<Path> paths = mapperPaths(REPO_ROOT);
        assertThat(paths).as("Git 清单必须包含生产 Mapper 资源").isNotEmpty();

        DocumentBuilder parser = mapperParser();
        List<MapperSource> sources = new ArrayList<>();
        for (Path path : paths) {
            String xml = Files.readString(REPO_ROOT.resolve(path), StandardCharsets.UTF_8);
            sources.add(readMapper(parser, path.toString(), xml));
        }

        assertThat(fixedAssignments(sources))
                .as("状态写入必须参数化，固定业务谓词可以保留在 WHERE 或 SELECT 中")
                .isEmpty();
    }

    @Test
    @DisplayName("扩展模块中的 Mapper 与共享片段随 Git 清单发现，忽略备份不参与扫描")
    void shouldDiscoverMapperResources_whenModuleNamesAndFileNamesChange(@TempDir Path repo) throws Exception {
        Process init = new ProcessBuilder("git", "init", "-q")
                .directory(repo.toFile())
                .inheritIO()
                .start();
        assertThat(init.waitFor()).isZero();
        Files.writeString(repo.resolve(".gitignore"), "backup/\n");
        Path mapper = Path.of("new/nested module/src/main/resources/mapper/custom/Renamed.xml");
        Path fragment = Path.of("shared/src/main/resources/mapper/SharedQueries.xml");
        Path ignored = Path.of("backup/src/main/resources/mapper/CopyMapper.xml");
        for (Path relative : List.of(mapper, fragment, ignored)) {
            Path file = repo.resolve(relative);
            Files.createDirectories(file.getParent());
            Files.writeString(file, "<mapper namespace=\"test\"/>");
        }

        assertThat(mapperPaths(repo)).containsExactly(mapper, fragment);
    }

    @Test
    @DisplayName("动态 SET 的首个目标赋值与带别名的固定状态赋值均会被拦截")
    void shouldDetectFixedStatusAssignment_whenSetIsDynamicOrAliased() throws Exception {
        String mapper = """
        <mapper namespace="sample">
          <update id="dynamic">
            UPDATE batch.example
            <set>
              <if test="enabled">run_status = 'SUCCESS',</if>
              updated_at = current_timestamp
            </set>
            WHERE id = #{id}
          </update>
          <select id="aliased">
            UPDATE batch.example e SET e.run_status = 'FAILED' WHERE id = #{id} RETURNING id
          </select>
        </mapper>
        """;

        MapperSource source = readMapper(mapperParser(), "local.xml", mapper);
        assertThat(fixedAssignments(List.of(source)))
                .containsExactly(
                        "local.xml#dynamic:run_status = 'SUCCESS'", "local.xml#aliased:e.run_status = 'FAILED'");
    }

    @Test
    @DisplayName("跨 Mapper 的引用片段展开后校验 UPSERT 的目标状态")
    void shouldDetectFixedStatusAssignment_whenUpsertIncludesSharedFragment() throws Exception {
        String mapper = """
        <mapper namespace="sample">
          <insert id="upsert">
            INSERT INTO batch.example (id, run_status) VALUES (#{id}, #{runStatus})
            ON CONFLICT (id) DO UPDATE SET <include refid="shared.assignment"/>
          </insert>
        </mapper>
        """;
        String fragments = """
        <mapper namespace="shared">
          <sql id="assignment">run_status = 'READY'</sql>
        </mapper>
        """;

        DocumentBuilder parser = mapperParser();
        MapperSource source = readMapper(parser, "local.xml", mapper);
        MapperSource shared = readMapper(parser, "fragments.xml", fragments);
        assertThat(fixedAssignments(List.of(source, shared))).containsExactly("local.xml#upsert:run_status = 'READY'");
    }

    @Test
    @DisplayName("查询与 CAS 谓词的固定状态允许保留，动态写入接收 Java 参数")
    void shouldAllowFixedPredicates_whenTargetStatusIsParameterized() throws Exception {
        String mapper = """
        <mapper namespace="sample">
          <select id="pending">
            SELECT id FROM batch.example WHERE dispatch_status = 'SENT' AND receipt_status = 'PENDING'
          </select>
          <update id="ack">
            UPDATE batch.example
            <trim prefix="SET" suffixOverrides=",">
              dispatch_status = #{dispatchStatus},
              receipt_status = #{receiptStatus},
            </trim>
            WHERE dispatch_status = 'SENT' AND receipt_status = 'PENDING'
          </update>
        </mapper>
        """;

        MapperSource source = readMapper(mapperParser(), "local.xml", mapper);
        assertThat(fixedAssignments(List.of(source))).isEmpty();
    }

    private static List<Path> mapperPaths(Path root) throws Exception {
        Process git = new ProcessBuilder(
                        "git",
                        "ls-files",
                        "--cached",
                        "--others",
                        "--exclude-standard",
                        "-z",
                        "--",
                        "**/src/main/resources/mapper/**")
                .directory(root.toFile())
                .redirectError(ProcessBuilder.Redirect.INHERIT)
                .start();
        String output = new String(git.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(git.waitFor()).as("Git Mapper 清单").isZero();
        return Arrays.stream(output.split("\\x00"))
                .filter(path -> path.endsWith(".xml"))
                .map(Path::of)
                .filter(path -> Files.isRegularFile(root.resolve(path)))
                .distinct()
                .sorted()
                .toList();
    }

    private static DocumentBuilder mapperParser() throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setExpandEntityReferences(false);
        return factory.newDocumentBuilder();
    }

    private static MapperSource readMapper(DocumentBuilder parser, String path, String xml) throws Exception {
        Element mapper = parser.parse(new InputSource(new StringReader(xml))).getDocumentElement();
        return new MapperSource(path, mapper.getAttribute("namespace"), childElements(mapper));
    }

    private static List<Element> childElements(Element parent) {
        List<Element> children = new ArrayList<>();
        for (Node child = parent.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element element) {
                children.add(element);
            }
        }
        return children;
    }

    private static List<String> fixedAssignments(List<MapperSource> sources) {
        Map<String, Element> fragments = new HashMap<>();
        for (MapperSource source : sources) {
            for (Element element : source.elements()) {
                if ("sql".equals(element.getTagName())) {
                    String id = qualifiedId(source.namespace(), element.getAttribute("id"));
                    assertThat(fragments.put(id, element))
                            .as("SQL 片段 %s 重复登记", id)
                            .isNull();
                }
            }
        }

        List<String> violations = new ArrayList<>();
        for (MapperSource source : sources) {
            for (Element statement : source.elements()) {
                if (STATEMENTS.contains(statement.getTagName())) {
                    String label = source.path() + "#" + statement.getAttribute("id");
                    StringBuilder sql = new StringBuilder();
                    appendSql(statement, source.namespace(), fragments, sql);
                    collectAssignments(sql.toString(), label, violations);
                }
            }
        }
        return violations;
    }

    private static String qualifiedId(String namespace, String id) {
        return id.contains(".") ? id : namespace + "." + id;
    }

    private static void appendSql(
            Element element, String namespace, Map<String, Element> fragments, StringBuilder sql) {
        String tag = element.getTagName();
        if ("include".equals(tag)) {
            String id = qualifiedId(namespace, element.getAttribute("refid"));
            Element fragment = fragments.get(id);
            assertThat(fragment).as("SQL 引用片段 %s", id).isNotNull();
            appendSql(fragment, namespace, fragments, sql);
            return;
        }

        // 动态 SET/WHERE 与普通 SQL 关键字等价，保留 trim/foreach 形成的 SQL 边界。
        String prefix =
                switch (tag) {
                    case "set" -> "SET";
                    case "where" -> "WHERE";
                    case "trim" -> element.getAttribute("prefix");
                    case "foreach" -> element.getAttribute("open");
                    default -> "";
                };
        sql.append(' ').append(prefix).append(' ');
        for (Node child = element.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element dynamic) {
                appendSql(dynamic, namespace, fragments, sql);
            } else if (child.getNodeType() == Node.TEXT_NODE || child.getNodeType() == Node.CDATA_SECTION_NODE) {
                sql.append(child.getNodeValue());
            }
        }
        if ("trim".equals(tag)) {
            sql.append(element.getAttribute("suffix"));
        } else if ("foreach".equals(tag)) {
            sql.append(element.getAttribute("close"));
        }
        sql.append(' ');
    }

    private static void collectAssignments(String sql, String label, List<String> violations) {
        Matcher matcher = SQL_TOKEN.matcher(sql);
        List<String> tokens = new ArrayList<>();
        while (matcher.find()) {
            String token = matcher.group();
            if (!token.startsWith("--") && !token.startsWith("/*")) {
                tokens.add(token);
            }
        }

        // 子查询中的 WHERE/逗号不改变外层 SET 边界。
        Set<Integer> assignments = new HashSet<>();
        int depth = 0;
        for (int index = 0; index < tokens.size(); index++) {
            String token = tokens.get(index).toUpperCase(Locale.ROOT);
            switch (token) {
                case "(" -> depth++;
                case ")" -> {
                    assignments.remove(depth);
                    depth--;
                }
                case "WHERE", "RETURNING", ";" -> assignments.remove(depth);
                case "FROM" -> {
                    if (index == 0 || !"DISTINCT".equalsIgnoreCase(tokens.get(index - 1))) {
                        assignments.remove(depth);
                    }
                }
                case "SET" -> {
                    assignments.add(depth);
                    checkAssignment(tokens, index + 1, label, violations);
                }
                case "," -> {
                    if (assignments.contains(depth)) {
                        checkAssignment(tokens, index + 1, label, violations);
                    }
                }
                default -> {
                    // 其他 SQL token 不改变 SET 边界。
                }
            }
        }
    }

    private static void checkAssignment(List<String> tokens, int start, String label, List<String> violations) {
        int column = start;
        if (column + 2 < tokens.size() && ".".equals(tokens.get(column + 1))) {
            column += 2;
        }
        if (column + 2 >= tokens.size() || !"=".equals(tokens.get(column + 1))) {
            return;
        }
        String name = tokens.get(column).replace("\"", "").toLowerCase(Locale.ROOT);
        String value = tokens.get(column + 2);
        if (("status".equals(name) || name.endsWith("_status"))
                && STATUS_LITERAL.matcher(value).matches()) {
            String field = String.join("", tokens.subList(start, column + 1));
            violations.add(label + ":" + field + " = " + value);
        }
    }

    private record MapperSource(String path, String namespace, List<Element> elements) {}
}
