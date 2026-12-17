package org.operaton.examples.liabilityclaimsopenshift.engine;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.kthoms.operaton.connector.aillm.LlmModelConfig;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CapitolAiLlmPluginTest {

    @Test
    void modelsComeFromEnvironment() {
        var plugin = new CapitolAiLlmPlugin(Map.of(
                "OLLAMA_BASE_URL", "http://ollama.example:11434/v1",
                "LLM_TEXT_MODEL", "qwen2.5:7b"));

        assertThat(plugin.getModels()).containsOnlyKeys("default");
        LlmModelConfig model = plugin.getModels().get("default");
        assertThat(model.getProvider()).isEqualTo("openai");
        assertThat(model.getBaseUrl()).isEqualTo("http://ollama.example:11434/v1");
        assertThat(model.getModel()).isEqualTo("qwen2.5:7b");
        assertThat(model.getTemperature()).isEqualTo(0.0);
        assertThat(model.getTimeout()).isEqualTo(Duration.ofSeconds(120));
        assertThat(model.isAllowInsecureHttp()).isTrue();
    }

    @Test
    void defaultsApplyWhenUnset() {
        var plugin = new CapitolAiLlmPlugin(Map.of());

        LlmModelConfig model = plugin.getModels().get("default");
        assertThat(model.getBaseUrl()).isEqualTo("http://host.crc.testing:11434/v1");
        assertThat(model.getModel()).isEqualTo("qwen2.5:3b");
    }

    @Test
    void blankValuesFallBackToDefaults() {
        var plugin = new CapitolAiLlmPlugin(Map.of("OLLAMA_BASE_URL", " ", "LLM_TEXT_MODEL", ""));

        LlmModelConfig model = plugin.getModels().get("default");
        assertThat(model.getBaseUrl()).isEqualTo("http://host.crc.testing:11434/v1");
        assertThat(model.getModel()).isEqualTo("qwen2.5:3b");
    }
}
