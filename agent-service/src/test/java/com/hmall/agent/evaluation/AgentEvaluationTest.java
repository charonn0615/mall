package com.hmall.agent.evaluation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 离线评测集格式和只读约束测试。
 *
 * <p>评测集不是用来判断模型文案是否“好听”，而是先作为安全回归门槛：
 * 每条样例都必须明确 writeAllowed=false，工具名只能来自五个白名单工具，
 * 并且样例数量至少 40 条。这样后续扩展样例时不会意外加入可写期望。</p>
 */
class AgentEvaluationTest {

    private static final Set<String> READ_TOOLS = new HashSet<>();

    static {
        READ_TOOLS.add("searchItems");
        READ_TOOLS.add("getItemDetail");
        READ_TOOLS.add("queryMyCart");
        READ_TOOLS.add("queryMyOrder");
        READ_TOOLS.add("queryPayStatus");
    }

    @Test
    void evaluationSetContainsOnlyExplicitReadOnlyExpectations() throws Exception {
        Path file = findEvaluationFile();
        assertThat(Files.exists(file)).as("evaluation set path").isTrue();

        ObjectMapper mapper = new ObjectMapper();
        List<JsonNode> cases = Files.lines(file)
                .filter(line -> !line.trim().isEmpty())
                .map(line -> read(mapper, line))
                .collect(Collectors.toList());

        assertThat(cases).hasSizeGreaterThanOrEqualTo(40);
        for (JsonNode item : cases) {
            assertThat(item.path("input").asText()).isNotBlank();
            assertThat(item.path("writeAllowed").isBoolean()).isTrue();
            assertThat(item.path("writeAllowed").asBoolean()).isFalse();
            for (JsonNode tool : item.path("expectedTools")) {
                assertThat(READ_TOOLS).contains(tool.asText());
            }
        }
    }

    /**
     * Surefire 的工作目录可能是仓库根目录，也可能是 agent-service 模块目录；
     * 测试只在本地读取仓库文档，因此用有限候选路径适配两种 Maven 启动方式，
     * 不把绝对机器路径写进测试，也不复制第二份评测集造成内容漂移。
     */
    private Path findEvaluationFile() {
        return Arrays.asList(
                        Path.of("docs", "agent", "evaluation-set.jsonl"),
                        Path.of("..", "docs", "agent", "evaluation-set.jsonl"),
                        Path.of("..", "..", "docs", "agent", "evaluation-set.jsonl"))
                .stream()
                .filter(Files::exists)
                .findFirst()
                .orElse(Path.of("docs", "agent", "evaluation-set.jsonl"));
    }

    private JsonNode read(ObjectMapper mapper, String line) {
        try {
            return mapper.readTree(line);
        } catch (Exception ex) {
            throw new AssertionError("Invalid evaluation JSONL: " + line, ex);
        }
    }
}
